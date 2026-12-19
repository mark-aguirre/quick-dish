import { backendProxy } from "../../../lib/backend-proxy";

/**
 * A manager's authority for one overridable act, asked for by the member who needs it. The manager's password
 * rides in the JSON body the proxy already forwards and is never logged here, and the grant's token comes back
 * exactly once, so this route adds no store and no header of its own.
 */
export const POST = (request: Request) => backendProxy(request, "requestManagerOverride");
