import { startDemoSession } from "../../../../lib/demo-signin";

export const dynamic = "force-dynamic";

/** Starts the read-only demo of the administrator's console. The experience is this file's constant: no body, query or header chooses it. */
export async function POST(request: Request): Promise<Response> {
  return startDemoSession(request, "admin");
}
