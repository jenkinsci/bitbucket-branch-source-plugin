/*
 * The MIT License
 *
 * Copyright (c) 2026, Taboola
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package com.cloudbees.jenkins.plugins.bitbucket.impl.webhook.server;

import com.cloudbees.jenkins.plugins.bitbucket.BitbucketSCMSource;
import com.cloudbees.jenkins.plugins.bitbucket.BranchSCMHead;
import com.cloudbees.jenkins.plugins.bitbucket.api.BitbucketMockApiFactory;
import com.cloudbees.jenkins.plugins.bitbucket.api.BitbucketPullRequest;
import com.cloudbees.jenkins.plugins.bitbucket.api.endpoint.BitbucketEndpoint;
import com.cloudbees.jenkins.plugins.bitbucket.hooks.HookEventType;
import com.cloudbees.jenkins.plugins.bitbucket.server.client.BitbucketServerAPIClient;
import com.cloudbees.jenkins.plugins.bitbucket.server.client.pullrequest.BitbucketServerPullRequest;
import com.cloudbees.jenkins.plugins.bitbucket.server.client.pullrequest.BitbucketServerPullRequestDestination;
import com.cloudbees.jenkins.plugins.bitbucket.server.client.repository.BitbucketServerRepository;
import com.cloudbees.jenkins.plugins.bitbucket.trait.BranchDiscoveryTrait;
import com.cloudbees.jenkins.plugins.bitbucket.trait.ForkPullRequestDiscoveryTrait;
import com.cloudbees.jenkins.plugins.bitbucket.trait.OriginPullRequestDiscoveryTrait;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import jenkins.scm.api.trait.SCMSourceTrait;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@WithJenkins
class ServerPushEventPullRequestsTest {

    private static final String SERVER_URL = "http://localhost:7990";
    private static final String PUSHED_REF = "refs/heads/main";

    @SuppressWarnings("unused")
    private static JenkinsRule rule;

    private ServerPushEvent event;
    private BitbucketServerAPIClient api;
    private BitbucketServerPullRequest outgoing;
    private BitbucketServerPullRequest incoming;

    @BeforeAll
    static void init(JenkinsRule rule) {
        ServerPushEventPullRequestsTest.rule = rule;
    }

    @BeforeEach
    void setup() throws Exception {
        BitbucketEndpoint endpoint = mock(BitbucketEndpoint.class);
        when(endpoint.getServerURL()).thenReturn(SERVER_URL);
        ServerPushWebhookProcessor processor = new ServerPushWebhookProcessor() {
            @Override
            public void notifyEvent(SCMHeadEvent<?> scmEvent, int delaySeconds) {
                event = (ServerPushEvent) scmEvent;
            }
        };
        processor.process(HookEventType.SERVER_REFS_CHANGED.getKey(), loadResource("pushPayload.json"), Collections.emptyMap(), endpoint);
        assertThat(event).isNotNull();

        outgoing = pullRequest("1");
        incoming = pullRequest("2");
        api = mock(BitbucketServerAPIClient.class);
        when(api.getOutgoingOpenPullRequests(anyString())).thenReturn(List.of(outgoing));
        when(api.getIncomingOpenPullRequests(anyString())).thenReturn(List.of(incoming));
        BitbucketMockApiFactory.add(SERVER_URL, api);
    }

    @AfterEach
    void cleanup() {
        BitbucketMockApiFactory.remove(SERVER_URL);
    }

    @Test
    void push_to_target_branch_does_not_load_incoming_pull_requests_when_only_head_is_built() throws Exception {
        BitbucketSCMSource source = source(
            new OriginPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.HEAD)),
            new ForkPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.HEAD), new ForkPullRequestDiscoveryTrait.TrustTeamForks()));

        Map<SCMHead, SCMRevision> heads = event.heads(source);
        assertThat(heads).containsKey(new BranchSCMHead("main"));
        assertThat(idsOf(event.getPullRequests(source))).containsExactly("1");

        verify(api).getOutgoingOpenPullRequests(PUSHED_REF);
        verify(api, never()).getIncomingOpenPullRequests(anyString());
    }

    @Test
    void push_to_target_branch_loads_incoming_pull_requests_when_origin_merge_is_built() throws Exception {
        BitbucketSCMSource source = source(
            new OriginPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.MERGE)));

        assertThat(idsOf(event.getPullRequests(source))).containsExactlyInAnyOrder("1", "2");
        verify(api).getIncomingOpenPullRequests(PUSHED_REF);
    }

    @Test
    void push_to_target_branch_loads_incoming_pull_requests_when_fork_merge_is_built() throws Exception {
        BitbucketSCMSource source = source(
            new OriginPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.HEAD)),
            new ForkPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.HEAD, ChangeRequestCheckoutStrategy.MERGE),
                new ForkPullRequestDiscoveryTrait.TrustTeamForks()));

        assertThat(idsOf(event.getPullRequests(source))).containsExactlyInAnyOrder("1", "2");
        verify(api).getIncomingOpenPullRequests(PUSHED_REF);
    }

    @Test
    void head_only_and_merge_sources_with_the_same_credentials_do_not_share_cached_pull_requests() throws Exception {
        BitbucketSCMSource headOnly = source(
            new OriginPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.HEAD)));
        BitbucketSCMSource merge = source(
            new OriginPullRequestDiscoveryTrait(EnumSet.of(ChangeRequestCheckoutStrategy.MERGE)));

        assertThat(idsOf(event.getPullRequests(headOnly))).containsExactly("1");
        assertThat(idsOf(event.getPullRequests(merge))).containsExactlyInAnyOrder("1", "2");
    }

    private static BitbucketSCMSource source(SCMSourceTrait... prTraits) {
        BitbucketSCMSource source = new BitbucketSCMSource("amuniz", "test-repos");
        source.setServerUrl(SERVER_URL);
        List<SCMSourceTrait> traits = new ArrayList<>();
        traits.add(new BranchDiscoveryTrait(true, false));
        traits.addAll(List.of(prTraits));
        source.setTraits(traits);
        return source;
    }

    private static BitbucketServerPullRequest pullRequest(String id) {
        BitbucketServerPullRequest pullRequest = mock(BitbucketServerPullRequest.class);
        when(pullRequest.getId()).thenReturn(id);
        BitbucketServerRepository otherRepository = mock(BitbucketServerRepository.class);
        when(otherRepository.getOwnerName()).thenReturn("other");
        when(otherRepository.getRepositoryName()).thenReturn("other-repo");
        BitbucketServerPullRequestDestination destination = mock(BitbucketServerPullRequestDestination.class);
        when(destination.getRepository()).thenReturn(otherRepository);
        when(pullRequest.getDestination()).thenReturn(destination);
        return pullRequest;
    }

    private static Set<String> idsOf(Iterable<BitbucketPullRequest> pullRequests) {
        Set<String> ids = new HashSet<>();
        for (BitbucketPullRequest pullRequest : pullRequests) {
            ids.add(pullRequest.getId());
        }
        return ids;
    }

    private String loadResource(String resource) throws IOException {
        try (InputStream stream = getClass().getResourceAsStream(resource)) {
            return IOUtils.toString(stream, StandardCharsets.UTF_8);
        }
    }
}
