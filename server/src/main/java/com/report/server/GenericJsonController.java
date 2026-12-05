package com.report.server;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reusable GET/PUT handler for JSON blob endpoints. */
public final class GenericJsonController {

    private static final Logger log = LoggerFactory.getLogger(GenericJsonController.class);

    private final JsonBlobRepository repo;
    private final String resourceName;
    private final String emptyResponse;
    private final JsonBlobRepository definitionsRepo;

    public GenericJsonController(
            JsonBlobRepository repo, String resourceName, String emptyResponse) {
        this(repo, resourceName, emptyResponse, null);
    }

    public GenericJsonController(
            JsonBlobRepository repo,
            String resourceName,
            String emptyResponse,
            JsonBlobRepository definitionsRepo) {
        this.repo = repo;
        this.resourceName = resourceName;
        this.emptyResponse = emptyResponse;
        this.definitionsRepo = definitionsRepo;
    }

    /** GET /{id} */
    public void get(Context ctx) {
        String id = RequestValidator.validateId(ctx);
        if (id == null) return;

        if (definitionsRepo != null && !TemplateController.ownsTemplate(ctx, definitionsRepo, id)) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        Optional<String> json = repo.get(id);
        ctx.status(HttpStatus.OK);
        ctx.contentType("application/json");
        ctx.result(json.orElse(emptyResponse));
    }

    /** PUT /{id} */
    public void put(Context ctx) {
        String id = RequestValidator.validateId(ctx);
        if (id == null) return;

        if (definitionsRepo != null && !TemplateController.ownsTemplate(ctx, definitionsRepo, id)) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        String body = ctx.body();
        if (!RequestValidator.validateJson(ctx, body)) return;

        repo.put(id, body);
        log.info("Saved {} for id: {}", resourceName, id);

        ctx.status(HttpStatus.OK);
        ctx.json(Map.of("status", "saved", "id", id));
    }
}
