import { z } from "zod";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const uuid = z.string().regex(UUID);

export const promotionStatusSchema = z.enum(["DRAFT", "SCHEDULED", "ACTIVE", "PAUSED", "ENDED", "LIMIT_REACHED"]);
export const promotionTypeSchema = z.enum(["PERCENTAGE", "FIXED_AMOUNT", "BUY_X_GET_Y", "FREE_ITEM", "BUNDLE"]);
export const qualifierScopeSchema = z.enum(["SCOPE_TARGETS", "REWARD_PRODUCT"]);
export const promotionActivationSchema = z.enum(["AUTOMATIC", "PROMO_CODE"]);
export const promotionStackingSchema = z.enum(["EXCLUSIVE", "COMPATIBLE"]);
export const permitRequirementSchema = z.enum(["YES", "NO", "NOT_SURE"]);

const rewardSchema = z.object({
  percentageBasisPoints: z.number().int().min(1).max(10000).nullable(),
  fixedDiscountCentavos: z.number().int().min(0).nullable(),
  maximumDiscountCentavos: z.number().int().min(0).nullable(),
  buyQuantity: z.number().int().min(1).max(99).nullable().optional(),
  qualifierScope: qualifierScopeSchema.nullable().optional(),
  rewardQuantity: z.number().int().min(1).max(99).nullable().optional(),
  rewardProductId: uuid.nullable().optional(),
  rewardDiscountBasisPoints: z.number().int().min(1).max(10000).nullable().optional(),
  bundlePriceCentavos: z.number().int().min(0).nullable().optional(),
  bundleGroups: z
    .array(
      z.object({
        position: z.number().int().min(0),
        name: z.string(),
        requiredQuantity: z.number().int().min(1).max(99),
        targets: z.array(z.object({ type: z.enum(["PRODUCT", "CATEGORY"]), targetId: uuid })),
      }),
    )
    .optional(),
});
const targetSchema = z.object({
  purpose: z.enum(["INCLUDE", "EXCLUDE"]),
  type: z.enum(["PRODUCT", "CATEGORY", "TABLE"]),
  targetId: uuid,
});
const scheduleSchema = z.object({
  dayOfWeek: z.enum(["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]),
  startsAt: z.string(),
  endsAt: z.string(),
});
const usageLimitsSchema = z.object({
  maximumRedemptions: z.number().int().min(1).nullable(),
  maximumBudgetCentavos: z.number().int().min(0).nullable(),
});
const complianceSchema = z.object({
  permitRequirement: permitRequirementSchema,
  agency: z.string().nullable(),
  permitNumber: z.string().nullable(),
  validFrom: z.string().nullable(),
  validUntil: z.string().nullable(),
});

export const promotionSchema = z.object({
  id: uuid,
  name: z.string(),
  lifecycle: z.enum(["DRAFT", "PUBLISHED", "PAUSED", "ARCHIVED"]),
  status: promotionStatusSchema,
  type: promotionTypeSchema,
  activation: promotionActivationSchema,
  code: z.string().nullable().optional(),
  stacking: promotionStackingSchema,
  priority: z.number().int(),
  startsAt: z.string(),
  endsAt: z.string(),
  minimumSpendCentavos: z.number().int().min(0),
  reward: rewardSchema,
  includeAddOns: z.boolean(),
  targets: z.array(targetSchema),
  schedules: z.array(scheduleSchema),
  usageLimits: usageLimitsSchema,
  usage: z.object({
    redemptions: z.number().int().min(0),
    discountCentavos: z.number().int().min(0),
    reservedRedemptions: z.number().int().min(0),
    reservedDiscountCentavos: z.number().int().min(0),
  }),
  compliance: complianceSchema,
  currentRevision: z.number().int().min(1),
  publishedRevision: z.number().int().min(1).nullable().optional(),
  version: z.number().int().min(0),
  createdAt: z.string(),
  updatedAt: z.string(),
});

export const promotionPageSchema = z.object({
  items: z.array(promotionSchema),
  page: z.number().int().min(0),
  size: z.number().int().min(1).max(100),
  totalElements: z.number().int().min(0),
  totalPages: z.number().int().min(0),
});

const centavos = z.number().int().min(0);
const count = z.number().int().min(0);

export const promotionAnalyticsSchema = z.object({
  promotionId: uuid,
  name: z.string(),
  from: z.string().nullable(),
  to: z.string().nullable(),
  totals: z.object({
    paidOrders: count,
    catalogGrossCentavos: centavos,
    promotionDiscountCentavos: centavos,
    merchantDiscountCentavos: centavos,
    salesAfterMerchantPromotionCentavos: centavos,
    statutoryDiscountCentavos: centavos,
    paidSalesCentavos: centavos,
    averagePaidOrderCentavos: centavos,
  }),
  revisions: z.array(
    z.object({
      revision: z.number().int().min(1),
      name: z.string(),
      publishedAt: z.string().nullable(),
      paidOrders: count,
      promotionDiscountCentavos: centavos,
      paidSalesCentavos: centavos,
    }),
  ),
  products: z.array(
    z.object({ productId: uuid, name: z.string(), quantity: count, promotionDiscountCentavos: centavos }),
  ),
  tables: z.array(
    z.object({
      tableId: uuid,
      label: z.string(),
      paidOrders: count,
      promotionDiscountCentavos: centavos,
      paidSalesCentavos: centavos,
    }),
  ),
});

export const promotionProblemSchema = z.object({
  type: z.string().optional(),
  title: z.string().optional(),
  status: z.number().int().optional(),
  errors: z.array(z.object({ field: z.string(), message: z.string() })).optional(),
});

export type Promotion = z.infer<typeof promotionSchema>;
export type PromotionStatus = z.infer<typeof promotionStatusSchema>;
export type PromotionType = z.infer<typeof promotionTypeSchema>;
export type PromotionActivation = z.infer<typeof promotionActivationSchema>;
export type PromotionStacking = z.infer<typeof promotionStackingSchema>;
export type PermitRequirement = z.infer<typeof permitRequirementSchema>;
export type QualifierScope = z.infer<typeof qualifierScopeSchema>;
export type PromotionTarget = z.infer<typeof targetSchema>;
export type PromotionBundleGroup = NonNullable<z.infer<typeof rewardSchema>["bundleGroups"]>[number];
export type PromotionBundleTarget = PromotionBundleGroup["targets"][number];
export type PromotionSchedule = z.infer<typeof scheduleSchema>;
export type PromotionAnalytics = z.infer<typeof promotionAnalyticsSchema>;
