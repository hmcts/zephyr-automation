package uk.hmcts.zephyr.automation.zephyr;

import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Client;
import feign.Feign;
import feign.Request;
import feign.Response;
import feign.form.FormData;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import uk.hmcts.zephyr.automation.zephyr.models.ZephyrExecutionSearchResponse;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ZephyrAttachmentTest {

    @Test
    void given_executionEvidence_when_attaching_then_sendsRequiredQueryParametersAndMultipartFile() throws Exception {
        Client client = mock(Client.class);
        when(client.execute(any(), any())).thenAnswer(invocation -> Response.builder()
            .status(200)
            .reason("OK")
            .request(invocation.getArgument(0))
            .build());
        Feign.Builder builder = Feign.builder().client(client);
        Feign.Builder formBuilder = Feign.builder().client(client);

        try (MockedStatic<Feign> feign = mockStatic(Feign.class, CALLS_REAL_METHODS)) {
            feign.when(Feign::builder).thenReturn(builder, formBuilder);
            ZephyrExecutionSearchResponse.Execution execution = new ZephyrExecutionSearchResponse.Execution();
            execution.setId("execution-1");
            execution.setProjectId(10013);
            execution.setIssueId(10047L);
            execution.setCycleId("cycle-1");
            execution.setVersionId(-1);
            ZephyrImpl subject = new ZephyrImpl(new ObjectMapper(), "https://zephyr.local/connect", "access-key",
                "secret-key", "account-id");
            subject.attachEvidence(execution,
                new FormData("text/plain", "evidence.txt", "test evidence".getBytes(StandardCharsets.UTF_8)));

            ArgumentCaptor<Request> requestCaptor = ArgumentCaptor.forClass(Request.class);
            verify(client).execute(requestCaptor.capture(), any());
            Request request = requestCaptor.getValue();
            assertEquals("https://zephyr.local/connect/public/rest/api/1.0/attachment?entityName=execution"
                + "&entityId=execution-1&projectId=10013&issueId=10047&cycleId=cycle-1&versionId=-1"
                + "&comment=Automated%20test%20evidence", request.url());
            assertEquals(Request.HttpMethod.POST, request.httpMethod());
            String contentType = request.headers().get("Content-Type").iterator().next();
            assertTrue(contentType.startsWith("multipart/form-data;"), contentType);
            assertTrue(contentType.contains("boundary="), contentType);
            String body = new String(request.body(), StandardCharsets.UTF_8);
            assertTrue(body.contains("name=\"file\"; filename=\"evidence.txt\""));
            assertTrue(body.contains("Content-Type: text/plain"));
            assertTrue(body.contains("test evidence"));
        }
    }
}
