package dk.sundhedsdatastyrelsen.epportal.app

import io.javalin.http.BadRequestResponse
import io.javalin.http.Context
import io.javalin.http.Handler

/**
 * A handler for a page and its htmx fragments on the same path: `?fragment=<name>` picks one of the [partials],
 * without it the [page] is rendered (a 400 if there is none, e.g. for a POST that only has fragments).
 *
 * By convention `fragment` is the first query parameter, since it decides what the response is.
 */
fun withPartials(page: ((Context) -> Unit)?, vararg partials: Pair<String, (Context) -> Unit>): Handler {
    val byName = partials.toMap()
    return Handler { ctx ->
        val fragment = ctx.queryParam("fragment")
        if (fragment == null) {
            if (page == null) throw BadRequestResponse("Missing fragment")
            page(ctx)
        } else {
            val partial = byName[fragment] ?: throw BadRequestResponse("Unknown fragment")
            partial(ctx)
        }
    }
}
