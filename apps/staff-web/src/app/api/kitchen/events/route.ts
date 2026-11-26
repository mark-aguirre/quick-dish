import { backendProxy } from "../../../../lib/backend-proxy";
export const GET = (request: Request) => backendProxy(request, "streamKitchenEvents");
