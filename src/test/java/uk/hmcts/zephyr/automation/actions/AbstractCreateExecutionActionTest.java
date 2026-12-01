package uk.hmcts.zephyr.automation.actions;

import feign.form.FormData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.InOrder;
import uk.hmcts.zephyr.automation.Config;
import uk.hmcts.zephyr.automation.TagService;
import uk.hmcts.zephyr.automation.jira.JiraConfig;
import uk.hmcts.zephyr.automation.jira.JiraImpl;
import uk.hmcts.zephyr.automation.jira.models.JiraSearchResponse;
import uk.hmcts.zephyr.automation.jira.models.JiraTransition;
import uk.hmcts.zephyr.automation.jira.models.JiraTransitionRequest;
import uk.hmcts.zephyr.automation.support.TestUtil;
import uk.hmcts.zephyr.automation.zephyr.ZephyrImpl;
import uk.hmcts.zephyr.automation.zephyr.ZephyrConstants;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrBulkExecutionRequest;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrBulkExecutionResponse;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrCycle;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrCycleResponse;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrExecutionSearchResponse;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrExecutionStatusUpdateRequest;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractCreateExecutionActionTest {

    private static final String SUCCESS_STATUS_ID = "31";
    private static final String FAILED_STATUS_ID = "41";

    private MockedStatic<Config> configMock;
    private TagService<ZephyrTest> tagService;

    @BeforeEach
    void setUp() throws Exception {
        TestUtil.resetSingletons();
        String[] args = TestUtil.defaultArgs(
            Config.ActionType.CREATE_EXECUTION, Config.ProcessType.CYPRESS_JSON_REPORT);
        JiraConfig.instantiate(args);
        configMock = mockStatic(Config.class);
        configMock.when(Config::getGithubRepoBaseSrcDir).thenReturn("/repo");
        configMock.when(Config::getBasePath).thenReturn("/base");
        @SuppressWarnings("unchecked")
        TagService<ZephyrTest> tagServiceMock = mock(TagService.class);
        tagService = tagServiceMock;
    }

    @AfterEach
    void tearDown() throws Exception {
        if (configMock != null) {
            configMock.close();
        }
        TestUtil.resetSingletons();
    }

    @Test
    void givenMissingReportPath_whenConstructed_thenThrows() {
        configMock.when(Config::getReportPath).thenReturn(null);

        assertThrows(IllegalArgumentException.class, () -> new TestCreateExecutionAction(tagService));
    }

    @Test
    void givenTestsWithoutJiraKeys_whenProcessTests_thenSkipsZephyrInteractions() {
        configMock.when(Config::getReportPath).thenReturn("/tmp/report.json");
        TestCreateExecutionAction action = new TestCreateExecutionAction(tagService);
        ZephyrTest test = new DummyZephyrTest("Scenario without key", ZephyrConstants.ExecutionStatus.PASS);
        when(tagService.extractJiraKeyFromTag(test)).thenReturn(Optional.empty());

        action.processTests(List.of(test));

        configMock.verify(Config::getJira, never());
        configMock.verify(Config::getZephyr, never());
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "499, 499", "500, 500", "501, 500|1", "1000, 500|500", "1001, 500|500|1"})
    void given_testsWithJiraKeys_when_processing_then_updatesStatusesInBatchesOfAtMost500(
        int executionCount, String expectedBatchSizes) {
        ZephyrImpl zephyr = mock(ZephyrImpl.class);
        JiraImpl jira = mock(JiraImpl.class);
        configMock.when(Config::getReportPath).thenReturn("/tmp/report.json");
        configMock.when(Config::getZephyr).thenReturn(zephyr);
        configMock.when(Config::getJira).thenReturn(jira);
        configMock.when(Config::getExecutionBuild).thenReturn("Some-Build");
        configMock.when(Config::getExecutionEnvironment).thenReturn("Some-Env");
        final TestCreateExecutionAction action = new TestCreateExecutionAction(tagService);

        List<ZephyrTest> tests = IntStream.rangeClosed(1, executionCount)
            .mapToObj(index -> (ZephyrTest) new DummyZephyrTest(
                "Scenario " + index, ZephyrConstants.ExecutionStatus.PASS))
            .toList();
        for (int index = 0; index < tests.size(); index++) {
            when(tagService.extractJiraKeyFromTag(tests.get(index))).thenReturn(Optional.of("CASE-" + (index + 1)));
        }
        final List<String> issueKeys = IntStream.rangeClosed(1, executionCount)
            .mapToObj(index -> "CASE-" + index).toList();
        JiraSearchResponse searchResponse = JiraSearchResponse.builder()
            .issues(IntStream.rangeClosed(1, executionCount)
                .mapToObj(index -> JiraSearchResponse.JiraIssueSummary.builder()
                    .key("CASE-" + index).id(String.valueOf(index)).build()).toList())
            .build();
        when(jira.searchIssues(any())).thenReturn(searchResponse);

        ZephyrCycleResponse cycleResponse = new ZephyrCycleResponse();
        cycleResponse.setId("cycle-1");
        when(zephyr.createCycle(any())).thenReturn(cycleResponse);
        when(zephyr.addTestsToCycle(eq("cycle-1"), any())).thenReturn("job-123");
        when(zephyr.updateExecutionStatus(any())).thenReturn("status-job-123");
        when(zephyr.getAddTestsToCycleJobProgress(anyString()))
            .thenReturn(ZephyrBulkExecutionResponse.builder().progress(1.0).build());

        final List<String> executionIds = IntStream.rangeClosed(1, executionCount)
            .mapToObj(index -> "execution-" + index).toList();
        ZephyrExecutionSearchResponse executionSearchResponse = new ZephyrExecutionSearchResponse();
        executionSearchResponse.setExecutions(IntStream.rangeClosed(1, executionCount).mapToObj(index -> {
            ZephyrExecutionSearchResponse.Execution execution = new ZephyrExecutionSearchResponse.Execution();
            execution.setIssueKey("CASE-" + index);
            execution.setId("execution-" + index);
            return execution;
        }).toList());
        when(zephyr.searchExecutions("cycle-1", JiraConfig.getProjectId(), "-1", executionCount))
            .thenReturn(executionSearchResponse);

        action.processTests(tests);

        ArgumentCaptor<ZephyrCycle> zephyrCycleCaptor = ArgumentCaptor.forClass(ZephyrCycle.class);
        verify(zephyr).createCycle(zephyrCycleCaptor.capture());

        ZephyrCycle cycle = zephyrCycleCaptor.getValue();
        assertEquals("Automated Cycle -", cycle.getName().substring(0, 17));
        assertEquals("Cycle created automatically from Cucumber JSON report", cycle.getDescription());
        assertEquals(JiraConfig.getProjectId(), cycle.getProjectId());
        assertEquals("Some-Env", cycle.getEnvironment());
        assertEquals("Some-Build", cycle.getBuild());


        verify(jira).searchIssues(any());
        ArgumentCaptor<String> cycleIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<ZephyrBulkExecutionRequest> bulkExecutionCaptor =
            ArgumentCaptor.forClass(ZephyrBulkExecutionRequest.class);
        verify(zephyr).addTestsToCycle(cycleIdCaptor.capture(), bulkExecutionCaptor.capture());
        assertEquals("cycle-1", cycleIdCaptor.getValue());
        assertEquals(issueKeys, bulkExecutionCaptor.getValue().getIssues());

        ArgumentCaptor<ZephyrExecutionStatusUpdateRequest> statusCaptor =
            ArgumentCaptor.forClass(ZephyrExecutionStatusUpdateRequest.class);
        List<Integer> batchSizes = Arrays.stream(expectedBatchSizes.split("\\|"))
            .map(Integer::valueOf).toList();
        verify(zephyr, times(batchSizes.size())).updateExecutionStatus(statusCaptor.capture());
        List<ZephyrExecutionStatusUpdateRequest> requests = statusCaptor.getAllValues();
        assertEquals(batchSizes, requests.stream().map(request -> request.getExecutions().size()).toList());
        assertEquals(executionIds, requests.stream().flatMap(request -> request.getExecutions().stream()).toList());
        for (ZephyrExecutionStatusUpdateRequest request : requests) {
            assertEquals(ZephyrConstants.ExecutionStatus.PASS.getStatusId(), request.getStatus());
        }
        InOrder order = inOrder(zephyr);
        for (ZephyrExecutionStatusUpdateRequest request : requests) {
            order.verify(zephyr).updateExecutionStatus(request);
            order.verify(zephyr).getAddTestsToCycleJobProgress("status-job-123");
        }
    }

    @Nested
    class TransitionJiraIssueFromExecutionStatusUpdateTest {
        @Test
        void givenStatusIdsPresent_whenProcessTests_thenTransitionsEachJiraIssue() {
            ZephyrImpl zephyr = mock(ZephyrImpl.class);
            JiraImpl jira = mock(JiraImpl.class);
            configMock.when(Config::getReportPath).thenReturn("/tmp/report.json");
            configMock.when(Config::getZephyr).thenReturn(zephyr);
            configMock.when(Config::getJira).thenReturn(jira);
            configMock.when(Config::getExecutionBuild).thenReturn("Some-Build");
            configMock.when(Config::getExecutionEnvironment).thenReturn("Some-Env");
            configMock.when(Config::getSuccessStatusId).thenReturn(SUCCESS_STATUS_ID);
            configMock.when(Config::getFailedStatusId).thenReturn(FAILED_STATUS_ID);

            final TestCreateExecutionAction action = new TestCreateExecutionAction(tagService);
            final ZephyrTest passTest = new DummyZephyrTest("Scenario pass", ZephyrConstants.ExecutionStatus.PASS);
            final ZephyrTest failTest = new DummyZephyrTest("Scenario fail", ZephyrConstants.ExecutionStatus.FAIL);
            when(tagService.extractJiraKeyFromTag(passTest)).thenReturn(Optional.of("CASE-1"));
            when(tagService.extractJiraKeyFromTag(failTest)).thenReturn(Optional.of("CASE-2"));

            JiraSearchResponse searchResponse = JiraSearchResponse.builder()
                .issues(List.of(
                    JiraSearchResponse.JiraIssueSummary.builder().key("CASE-1").id("101").build(),
                    JiraSearchResponse.JiraIssueSummary.builder().key("CASE-2").id("102").build()
                ))
                .build();
            when(jira.searchIssues(any())).thenReturn(searchResponse);

            ZephyrCycleResponse cycleResponse = new ZephyrCycleResponse();
            cycleResponse.setId("cycle-1");
            when(zephyr.createCycle(any())).thenReturn(cycleResponse);
            when(zephyr.addTestsToCycle(eq("cycle-1"), any())).thenReturn("job-123");
            when(zephyr.updateExecutionStatus(any())).thenReturn("status-job-123");
            when(zephyr.getAddTestsToCycleJobProgress(anyString()))
                .thenReturn(ZephyrBulkExecutionResponse.builder().progress(1.0).build());

            ZephyrExecutionSearchResponse.Execution passExecution = new ZephyrExecutionSearchResponse.Execution();
            passExecution.setIssueKey("CASE-1");
            passExecution.setId("55");
            ZephyrExecutionSearchResponse.Execution failExecution = new ZephyrExecutionSearchResponse.Execution();
            failExecution.setIssueKey("CASE-2");
            failExecution.setId("56");
            ZephyrExecutionSearchResponse executionSearchResponse = new ZephyrExecutionSearchResponse();
            executionSearchResponse.setExecutions(List.of(passExecution, failExecution));
            when(zephyr.searchExecutions("cycle-1", JiraConfig.getProjectId(), "-1", 2)).thenReturn(
                executionSearchResponse);

            action.processTests(List.of(passTest, failTest));

            ArgumentCaptor<String> issueKeyCaptor = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<JiraTransitionRequest> transitionRequestCaptor =
                ArgumentCaptor.forClass(JiraTransitionRequest.class);
            verify(jira, times(2)).transitionIssue(issueKeyCaptor.capture(), transitionRequestCaptor.capture());

            List<String> issueKeys = issueKeyCaptor.getAllValues();
            List<String> transitionIds = transitionRequestCaptor.getAllValues().stream()
                .map(JiraTransitionRequest::getTransition)
                .map(JiraTransition::getId)
                .toList();

            assertEquals(List.of("CASE-1", "CASE-2"), issueKeys);
            assertEquals(List.of(SUCCESS_STATUS_ID, FAILED_STATUS_ID), transitionIds);
        }

        @ParameterizedTest
        @CsvSource(value = {
            "31,null",
            "null,41",
            "null,null"
        }, nullValues = "null")
        void givenInvalidStatusIdCombination_whenProcessTests_thenDoesNotTransitionJiraIssues(
            String successStatusId,
            String failedStatusId
        ) {
            ZephyrImpl zephyr = mock(ZephyrImpl.class);
            JiraImpl jira = mock(JiraImpl.class);
            configMock.when(Config::getReportPath).thenReturn("/tmp/report.json");
            configMock.when(Config::getZephyr).thenReturn(zephyr);
            configMock.when(Config::getJira).thenReturn(jira);
            configMock.when(Config::getExecutionBuild).thenReturn("Some-Build");
            configMock.when(Config::getExecutionEnvironment).thenReturn("Some-Env");
            configMock.when(Config::getSuccessStatusId).thenReturn(successStatusId);
            configMock.when(Config::getFailedStatusId).thenReturn(failedStatusId);

            final TestCreateExecutionAction action = new TestCreateExecutionAction(tagService);
            final ZephyrTest test = new DummyZephyrTest("Scenario pass", ZephyrConstants.ExecutionStatus.PASS);
            when(tagService.extractJiraKeyFromTag(test)).thenReturn(Optional.of("CASE-1"));

            JiraSearchResponse searchResponse = JiraSearchResponse.builder()
                .issues(List.of(JiraSearchResponse.JiraIssueSummary.builder().key("CASE-1").id("101").build()))
                .build();
            when(jira.searchIssues(any())).thenReturn(searchResponse);

            ZephyrCycleResponse cycleResponse = new ZephyrCycleResponse();
            cycleResponse.setId("cycle-1");
            when(zephyr.createCycle(any())).thenReturn(cycleResponse);
            when(zephyr.addTestsToCycle(eq("cycle-1"), any())).thenReturn("job-123");
            when(zephyr.updateExecutionStatus(any())).thenReturn("status-job-123");
            when(zephyr.getAddTestsToCycleJobProgress(anyString()))
                .thenReturn(ZephyrBulkExecutionResponse.builder().progress(1.0).build());

            ZephyrExecutionSearchResponse.Execution execution = new ZephyrExecutionSearchResponse.Execution();
            execution.setIssueKey("CASE-1");
            execution.setId("55");
            ZephyrExecutionSearchResponse executionSearchResponse = new ZephyrExecutionSearchResponse();
            executionSearchResponse.setExecutions(List.of(execution));
            when(zephyr.searchExecutions("cycle-1", JiraConfig.getProjectId(), "-1", 1)).thenReturn(
                executionSearchResponse);

            action.processTests(List.of(test));

            verify(jira, never()).transitionIssue(any(), any());
        }
    }

    @Test
    void attachFileToExecution_givenAttachment_whenCalled_thenInvokesZephyrClientWithFormData() {
        ZephyrImpl zephyr = mock(ZephyrImpl.class);
        configMock.when(Config::getZephyr).thenReturn(zephyr);
        configMock.when(Config::getReportPath).thenReturn("/tmp/report.json");
        configMock.when(Config::getZephyr).thenReturn(zephyr);
        configMock.when(Config::getExecutionBuild).thenReturn("Some-Build");
        configMock.when(Config::getExecutionEnvironment).thenReturn("Some-Env");
        final TestCreateExecutionAction action = new TestCreateExecutionAction(tagService);

        Attachment attachment = new TestAttachment("screenshot.png", "image/png", new byte[]{1, 2, 3});
        String executionId = "a1d2fbf8-a645-4b71-9cc9-f353e67305fd";

        ZephyrExecutionSearchResponse.Execution execution = new ZephyrExecutionSearchResponse.Execution();
        execution.setId(executionId);
        action.attachFileToExecution(execution, attachment);

        ArgumentCaptor<FormData> formDataCaptor = ArgumentCaptor.forClass(FormData.class);
        verify(zephyr).attachEvidence(eq(execution), formDataCaptor.capture());

        FormData formData = formDataCaptor.getValue();
        assertEquals(attachment.getContentType(), formData.getContentType());
        assertEquals(attachment.getFileName(), formData.getFileName());
        assertEquals(attachment.getContent(), formData.getData());
    }

    record TestAttachment(String fileName, String contentType, byte[] content) implements Attachment {
        @Override
        public String getFileName() {
            return TestAttachment.this.fileName;
        }

        @Override
        public String getContentType() {
            return TestAttachment.this.contentType;
        }

        @Override
        public byte[] getContent() {
            return TestAttachment.this.content;
        }
    }

    private static class TestCreateExecutionAction extends AbstractCreateExecutionAction<ZephyrTest> {
        TestCreateExecutionAction(TagService<ZephyrTest> tagService) {
            super(tagService);
        }

        @Override
        public void process() {
            // No-op for testing hooks around processTests
        }
    }

    private static class DummyZephyrTest implements ZephyrTest {
        private final String name;
        private final ZephyrConstants.ExecutionStatus status;

        DummyZephyrTest(String name, ZephyrConstants.ExecutionStatus status) {
            this.name = name;
            this.status = status;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getGitHubLink() {
            return "https://example";
        }

        @Override
        public String getNameAndLocation() {
            return name;
        }

        @Override
        public ZephyrConstants.ExecutionStatus getZephyrExecutionStatus() {
            return status;
        }

        @Override
        public String getLocationDisplayName() {
            return "feature";
        }
    }
}
