package uk.hmcts.zephyr.automation.zephyr.client;

import feign.Headers;
import feign.Param;
import feign.RequestLine;
import feign.form.FormData;

public interface ZephyrFormClient {

    @RequestLine("POST /public/rest/api/1.0/attachment?entityName=execution&entityId={entityId}"
                 + "&projectId={projectId}&issueId={issueId}&cycleId={cycleId}&versionId={versionId}"
                 + "&comment=Automated%20test%20evidence")
    @Headers("Content-Type: multipart/form-data")
    void attachEvidence(
        @Param("entityId") String entityId,
        @Param("projectId") Integer projectId,
        @Param("issueId") Long issueId,
        @Param("cycleId") String cycleId,
        @Param("versionId") Integer versionId,
        @Param("file") FormData formData
    );
}
