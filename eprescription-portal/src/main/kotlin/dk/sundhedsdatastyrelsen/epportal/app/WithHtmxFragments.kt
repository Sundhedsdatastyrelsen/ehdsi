package dk.sundhedsdatastyrelsen.epportal.app

import io.javalin.http.Context
import io.javalin.http.Handler
import io.javalin.http.NotFoundResponse

/**
 * A handler for a page and its htmx fragments on the same path: `?fragment=<name>` picks one of the [fragments],
 * without it the [page] is rendered (a 404 if there is none, e.g. for a POST that only has fragments).
 *
 * Page is nullable as there are paths that have no page, but do have fragments (POST /find-patient).
 */
fun withHtmxFragments(page: ((Context) -> Unit)?, vararg fragments: Pair<String, (Context) -> Unit>): Handler {
    val byName = fragments.toMap()
    return Handler { ctx ->
        val fragmentName = ctx.queryParam("fragment")
        if (fragmentName == null) {
            if (page == null) throw NotFoundResponse("Missing fragment")
            page(ctx)
        } else {
            val fragment = byName[fragmentName] ?: throw NotFoundResponse("Unknown fragment")
            fragment(ctx)
        }
    }
}
