import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function notFound(request: Request): Response {
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}

async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  let operation: StaffOperation | undefined;
  let pathParams: Record<string, string> | undefined;
  if (path.length === 1 && path[0] === "categories") operation = method === "GET" ? "listCategories" : method === "POST" ? "createCategory" : undefined;
  else if (path.length === 2 && path[0] === "categories" && UUID.test(path[1])) {
    operation = method === "GET" ? "getCategory" : method === "PUT" ? "updateCategory" : method === "DELETE" ? "deleteCategory" : undefined;
    pathParams = { categoryId: path[1] };
  } else if (path.length === 1 && path[0] === "products") operation = method === "GET" ? "listProducts" : method === "POST" ? "createProduct" : undefined;
  else if (path.length === 2 && path[0] === "products" && UUID.test(path[1])) {
    operation = method === "GET" ? "getProduct" : method === "PUT" ? "updateProduct" : method === "DELETE" ? "deleteProduct" : undefined;
    pathParams = { productId: path[1] };
  } else if (path.length === 3 && path[0] === "products" && UUID.test(path[1]) && path[2] === "availability" && method === "PATCH") {
    operation = "setProductAvailability";
    pathParams = { productId: path[1] };
  } else if (path.length === 3 && path[0] === "products" && UUID.test(path[1]) && path[2] === "restock" && method === "POST") {
    operation = "restockProduct";
    pathParams = { productId: path[1] };
  } else if (path.length === 1 && path[0] === "product-images" && method === "POST") operation = "uploadProductImage";
  else if (path.length === 2 && path[0] === "product-images" && UUID.test(path[1]) && method === "GET") {
    operation = "getProductImage";
    pathParams = { imageId: path[1] };
  }
  return operation ? backendProxy(request, operation, { pathParams }) : notFound(request);
}

export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
export const PUT = (request: Request, context: RouteContext) => handle(request, context, "PUT");
export const PATCH = (request: Request, context: RouteContext) => handle(request, context, "PATCH");
export const DELETE = (request: Request, context: RouteContext) => handle(request, context, "DELETE");
