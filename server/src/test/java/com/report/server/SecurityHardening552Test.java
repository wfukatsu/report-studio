package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.report.server.auth.AdminUserController;
import com.report.server.auth.AuthController;
import com.report.server.auth.Principal;
import com.report.server.auth.UserRecord;
import com.report.server.auth.UserRepository;
import com.report.server.job.BatchPdfOrchestrator;
import com.report.server.job.BatchPdfProcessor;
import com.report.server.job.JobController;
import com.report.server.job.JobRecord;
import com.report.server.job.JobRepository;
import com.report.server.job.JobStore;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Regression tests for Issue #552 Phase 1 security & stability fixes. */
class SecurityHardening552Test {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Principal ALICE = new Principal("alice", "Alice", Set.of("user"));
    private static final Principal BOB = new Principal("bob", "Bob", Set.of("user"));
    private static final Principal ADMIN = new Principal("admin", "Admin", Set.of("admin", "user"));

    private static String envelopeOwnedBy(String id, String owner, String visibility) {
        return """
        {"id":"%s","name":"T","created_at":1000,"updated_at":1000,"created_by":"%s","visibility":"%s","definition":{"id":"%s","pages":[]}}
        """
                .formatted(id, owner, visibility, id);
    }

    // ── 1. BindingResolveController blocks SystemNamespaces.PROTECTED ────────

    @Test
    void bindingResolve_rejectsProtectedSystemNamespaceEvenIfInOwnTemplate() throws Exception {
        ScalarDbGateway gateway = mock(ScalarDbGateway.class);
        JsonBlobRepository defs = mock(JsonBlobRepository.class);
        ProductCatalogService products = mock(ProductCatalogService.class);
        BindingResolveController ctrl = new BindingResolveController(gateway, defs, products);

        String maliciousEnvelope =
                """
                {
                  "id": "t-own",
                  "created_by": "alice",
                  "definition": {
                    "id": "t-own",
                    "schema": {
                      "groups": [{
                        "id": "g1",
                        "tableMeta": {"namespace": "report_studio", "tableName": "users"},
                        "fields": [{"key": "raw", "dbColumnName": "json_data"}]
                      }]
                    }
                  }
                }
                """;
        when(defs.get("t-own")).thenReturn(Optional.of(maliciousEnvelope));

        Context ctx = mock(Context.class);
        when(ctx.attribute("principal")).thenReturn(ALICE);
        when(ctx.pathParam("id")).thenReturn("t-own");
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "schema": {
                            "groups": [{
                              "id": "g1",
                              "tableMeta": {"namespace": "report_studio", "tableName": "users"},
                              "fields": [{"key": "raw", "dbColumnName": "json_data"}]
                            }]
                          },
                          "partitionKeys": {"g1": {"id": "admin"}}
                        }
                        """);

        ctrl.resolve(ctx);

        verify(gateway, never()).getTableMetadata(any(), any());
        ArgumentCaptor<String> bodyCap = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(bodyCap.capture());
        JsonNode resp = MAPPER.readTree(bodyCap.getValue());
        assertTrue(resp.path("errors").path("g1").asText("").contains("system namespace"));
        assertTrue(resp.path("resolved").isEmpty());
    }

    // ── 2. VersionController ownership checks ────────────────────────────────

    @Test
    void versionController_deniesNonOwnerOnListCreateRestore() throws Exception {
        var versionRepo = mock(VersionController.V2VersionRepository.class);
        var defs = mock(JsonBlobRepository.class);
        when(defs.get("t1")).thenReturn(Optional.of(envelopeOwnedBy("t1", "alice", "private")));

        VersionController ctrl = new VersionController(versionRepo, defs);

        for (String op : List.of("list", "create", "restore")) {
            Context ctx = mock(Context.class);
            when(ctx.attribute("principal")).thenReturn(BOB);
            when(ctx.pathParam("id")).thenReturn("t1");
            when(ctx.pathParam("vid")).thenReturn("v1");

            switch (op) {
                case "list" -> ctrl.list(ctx);
                case "create" -> ctrl.create(ctx);
                case "restore" -> ctrl.restore(ctx);
            }
            verify(ctx).status(HttpStatus.NOT_FOUND);
        }
        verify(versionRepo, never()).listVersions(any());
        verify(versionRepo, never()).createVersion(any(), any(), any(), anyLong());
        verify(versionRepo, never()).getVersion(any(), any());
    }

    // ── 3. BatchPdfController / PdfController / PdfJobController / Thumbnail ─

    @Test
    void batchPdfController_deniesNonOwnerTemplate() throws Exception {
        var defs = mock(JsonBlobRepository.class);
        var jobStore = mock(JobStore.class);
        var orchestrator = mock(BatchPdfOrchestrator.class);
        when(defs.get("t1")).thenReturn(Optional.of(envelopeOwnedBy("t1", "alice", "private")));

        BatchPdfController ctrl = new BatchPdfController(defs, jobStore, orchestrator);
        Context ctx = mock(Context.class);
        when(ctx.attribute("principal")).thenReturn(BOB);
        when(ctx.body()).thenReturn("{\"templateId\":\"t1\",\"responseIds\":[\"r1\"]}");

        ctrl.submitBatch(ctx);

        verify(ctx).status(HttpStatus.NOT_FOUND);
        verify(orchestrator, never()).submit(any(), any(), any(), any(), any(), any());
    }

    @Test
    void pdfController_deniesNonOwnerTemplate() throws Exception {
        var defs = mock(JsonBlobRepository.class);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            when(defs.get("t1")).thenReturn(Optional.of(envelopeOwnedBy("t1", "alice", "private")));
            PdfController ctrl = new PdfController(defs, exec);
            Context ctx = mock(Context.class);
            when(ctx.attribute("principal")).thenReturn(BOB);
            when(ctx.pathParam("id")).thenReturn("t1");

            ctrl.generate(ctx);
            verify(ctx).status(404);
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void pdfJobController_deniesNonOwnerTemplate() {
        var defs = mock(JsonBlobRepository.class);
        var jobStore = mock(JobStore.class);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        PdfJobController ctrl = new PdfJobController(defs, jobStore, exec);
        try {
            when(defs.get("t1")).thenReturn(Optional.of(envelopeOwnedBy("t1", "alice", "private")));
            Context ctx = mock(Context.class);
            when(ctx.attribute("principal")).thenReturn(BOB);
            when(ctx.body()).thenReturn("{\"templateId\":\"t1\"}");

            ctrl.submit(ctx);
            verify(ctx).status(HttpStatus.NOT_FOUND);
            verify(jobStore, never()).save(any());
        } finally {
            ctrl.shutdown();
            exec.shutdownNow();
        }
    }

    @Test
    void thumbnailController_deniesPrivateNonOwner_allowsShared() throws Exception {
        var defs = mock(JsonBlobRepository.class);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            when(defs.get("priv"))
                    .thenReturn(Optional.of(envelopeOwnedBy("priv", "alice", "private")));
            ThumbnailController ctrl = new ThumbnailController(defs, exec);
            Context ctx = mock(Context.class);
            when(ctx.attribute("principal")).thenReturn(BOB);
            when(ctx.pathParam("id")).thenReturn("priv");

            ctrl.get(ctx);
            verify(ctx).status(HttpStatus.NOT_FOUND);

            assertTrue(TemplateController.canRead(ctx, envelopeOwnedBy("pub", "alice", "shared")));
            assertTrue(TemplateController.canRead(ctx, envelopeOwnedBy("pub", "alice", "public")));
            assertFalse(
                    TemplateController.canRead(ctx, envelopeOwnedBy("priv", "alice", "private")));
        } finally {
            exec.shutdownNow();
        }
    }

    // ── 4. V1 JobController ownership & permit leak ──────────────────────────

    @Test
    void v1JobController_enforcesOwnershipAndDoesNotLeakPermitsOnBadBody() {
        JobRepository repo = mock(JobRepository.class);
        BatchPdfProcessor processor = mock(BatchPdfProcessor.class);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            JobController ctrl = new JobController(repo, processor, exec);
            JobRecord aliceJob =
                    JobRecord.create("job-1", "t1", JobRecord.TYPE_V1_BATCH, "alice", 1, 0);
            when(repo.findById("job-1")).thenReturn(Optional.of(aliceJob));
            when(repo.listAll()).thenReturn(List.of(aliceJob));

            // Bob cannot view, cancel, or download Alice's V1 job
            Context bobCtx = mock(Context.class);
            when(bobCtx.attribute("principal")).thenReturn(BOB);
            when(bobCtx.pathParam("id")).thenReturn("job-1");
            ctrl.status(bobCtx);
            verify(bobCtx).status(HttpStatus.NOT_FOUND);

            Context bobCancel = mock(Context.class);
            when(bobCancel.attribute("principal")).thenReturn(BOB);
            when(bobCancel.pathParam("id")).thenReturn("job-1");
            ctrl.cancel(bobCancel);
            verify(bobCancel).status(HttpStatus.NOT_FOUND);

            // 25 malformed JSON requests must not exhaust the 20-slot limiter
            for (int i = 0; i < 25; i++) {
                Context badCtx = mock(Context.class);
                when(badCtx.contentType()).thenReturn("application/json");
                when(badCtx.bodyAsClass(Map.class))
                        .thenThrow(new io.javalin.http.BadRequestResponse("bad json"));
                assertThrows(io.javalin.http.BadRequestResponse.class, () -> ctrl.submit(badCtx));
            }
            // A valid 26th request still gets admitted (not 429)
            Context okCtx = mock(Context.class);
            when(okCtx.attribute("principal")).thenReturn(ALICE);
            when(okCtx.contentType()).thenReturn("application/json");
            when(okCtx.bodyAsClass(Map.class)).thenReturn(Map.of("templateId", "t1"));
            ctrl.submit(okCtx);
            verify(okCtx).status(HttpStatus.ACCEPTED);
        } finally {
            exec.shutdownNow();
        }
    }

    // ── 5. GenericJsonController binding-tree ownership ──────────────────────

    @Test
    void genericJsonController_enforcesTemplateOwnershipWhenDefsRepoConfigured() {
        var repo = mock(JsonBlobRepository.class);
        var defs = mock(JsonBlobRepository.class);
        when(defs.get("t1")).thenReturn(Optional.of(envelopeOwnedBy("t1", "alice", "private")));
        var ctrl = new GenericJsonController(repo, "binding-tree", "{}", defs);

        Context ctx = mock(Context.class);
        when(ctx.attribute("principal")).thenReturn(BOB);
        when(ctx.pathParam("id")).thenReturn("t1");
        ctrl.get(ctx);
        verify(ctx).status(HttpStatus.NOT_FOUND);
        verify(repo, never()).get(any());
    }

    // ── 6. TemplateController.put preserves visibility & stamps owner ────────

    @Test
    void templateControllerPut_preservesVisibilityAndStampsOwnerOnNewId() throws Exception {
        var defs = mock(JsonBlobRepository.class);
        var ctrl = new TemplateController(defs);

        // Update existing shared template -> keeps visibility=shared
        when(defs.get("t-shared"))
                .thenReturn(Optional.of(envelopeOwnedBy("t-shared", "alice", "shared")));
        Context updateCtx = mock(Context.class);
        when(updateCtx.attribute("principal")).thenReturn(ALICE);
        when(updateCtx.pathParam("id")).thenReturn("t-shared");
        when(updateCtx.body())
                .thenReturn(
                        "{\"id\":\"t-shared\",\"metadata\":{\"documentName\":\"Updated\"},\"pages\":[]}");

        ctrl.put(updateCtx);
        ArgumentCaptor<String> savedExisting = ArgumentCaptor.forClass(String.class);
        verify(defs).put(eq("t-shared"), savedExisting.capture());
        JsonNode updatedEnv = MAPPER.readTree(savedExisting.getValue());
        assertEquals("shared", updatedEnv.path("visibility").asText());
        assertEquals("alice", updatedEnv.path("created_by").asText());

        // Create new template via PUT -> stamps created_by=alice and visibility=private
        when(defs.get("t-new")).thenReturn(Optional.empty());
        Context createCtx = mock(Context.class);
        when(createCtx.attribute("principal")).thenReturn(ALICE);
        when(createCtx.pathParam("id")).thenReturn("t-new");
        when(createCtx.body())
                .thenReturn(
                        "{\"id\":\"t-new\",\"metadata\":{\"documentName\":\"New\"},\"pages\":[]}");

        ctrl.put(createCtx);
        ArgumentCaptor<String> savedNew = ArgumentCaptor.forClass(String.class);
        verify(defs).put(eq("t-new"), savedNew.capture());
        JsonNode newEnv = MAPPER.readTree(savedNew.getValue());
        assertEquals("alice", newEnv.path("created_by").asText());
        assertEquals("private", newEnv.path("visibility").asText());
    }

    // ── 7. AdminUserController revokes sessions & guards last admin ──────────

    @Test
    void adminUserController_revokesSessionOnRoleChangeAndDelete_andBlocksLastAdminDemotion() {
        UserRepository userRepo = mock(UserRepository.class);
        AtomicReference<String> revoked = new AtomicReference<>();
        AdminUserController ctrl = new AdminUserController(userRepo, revoked::set);

        UserRecord soleAdmin = new UserRecord("admin", "Admin", "hash", Set.of("admin", "user"));
        when(userRepo.findById("admin")).thenReturn(Optional.of(soleAdmin));
        when(userRepo.list()).thenReturn(List.of(soleAdmin));

        // Demoting the last admin is rejected
        Context demoteCtx = mock(Context.class);
        when(demoteCtx.pathParam("id")).thenReturn("admin");
        when(demoteCtx.bodyAsClass(Map.class)).thenReturn(Map.of("roles", List.of("user")));
        ctrl.update(demoteCtx);
        verify(demoteCtx).status(HttpStatus.BAD_REQUEST);
        assertNull(revoked.get());

        // Deleting a user triggers session revocation
        UserRecord target = new UserRecord("bob", "Bob", "hash", Set.of("user"));
        when(userRepo.findById("bob")).thenReturn(Optional.of(target));
        Context delCtx = mock(Context.class);
        when(delCtx.attribute("principal")).thenReturn(ADMIN);
        when(delCtx.pathParam("id")).thenReturn("bob");
        ctrl.delete(delCtx);
        verify(userRepo).deleteOrThrow("bob");
        assertEquals("bob", revoked.get());
    }

    // ── 8. Production CORS/CSRF disables localhost & narrows auth exemption ──

    @Test
    void corsAndCsrf_disableLocalhostInProductionAndRequireOriginOnAuthMutations() {
        int[] devPorts = {5173, 5200};
        // Production ALLOWED_ORIGIN disables http://localhost:5173
        assertFalse(AppConfig.allowLocalDevOrigins("https://reports.example.com"));
        assertNotNull(
                ApiRoutes.csrfRejectReason(
                        "POST",
                        "/api/v2/templates/t1",
                        "http://localhost:5173",
                        null,
                        null,
                        8080,
                        "https://reports.example.com",
                        devPorts));
        assertNull(
                ApiRoutes.csrfRejectReason(
                        "POST",
                        "/api/v2/templates/t1",
                        "https://reports.example.com",
                        null,
                        null,
                        8080,
                        "https://reports.example.com",
                        devPorts));

        // Cookie-authenticated auth mutations require Origin (no longer exempt)
        assertNotNull(
                ApiRoutes.csrfRejectReason("POST", "/api/v1/auth/tokens", null, null, null, 8080));
        assertNotNull(
                ApiRoutes.csrfRejectReason(
                        "POST", "/api/v1/auth/change-profile", null, null, null, 8080));

        // Bogus Bearer header cannot silently authenticate via Cookie session
        AuthController authCtrl = mock(AuthController.class);
        ApiTokenController patCtrl = mock(ApiTokenController.class);
        Context ctx = mock(Context.class);
        when(ctx.header("Authorization")).thenReturn("Bearer invalid");
        when(authCtrl.resolveFromRequest(ctx)).thenReturn(ALICE);
        when(patCtrl.resolveFromBearer(ctx)).thenReturn(Principal.ANONYMOUS);
        assertTrue(ApiRoutes.resolvePrincipal(ctx, authCtrl, patCtrl, null).isAnonymous());
        verify(authCtrl, never()).resolveFromRequest(ctx);
    }
}
