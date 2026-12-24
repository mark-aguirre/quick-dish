import type { components } from "@quickdish/api-client";
import { z } from "zod";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

/**
 * The profile an unlock answers with. It is parsed rather than ignored so a reply that does not describe a staff
 * member is a refusal: the screen is about to come back, and it should only do that for a real answer.
 *
 * The roles in it are the ones the session already held — unlocking widens nothing — so this console keeps
 * reading access from the session cookie and never from this body.
 */
export const staffProfileSchema: z.ZodType<components["schemas"]["StaffProfile"]> = z.object({
  id: z.string().regex(UUID),
  restaurantId: z.string().regex(UUID),
  email: z.string().max(254),
  displayName: z.string().max(120),
  roles: z.array(z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN", "DEMO"])).max(5),
});
