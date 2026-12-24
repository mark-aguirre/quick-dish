import { TabsWorkspace } from "../../../features/tabs/TabsWorkspace";
import { requireStaffRoute } from "../../../lib/staff-guard";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
type Params = { tab?: string | string[] };
type Props = { searchParams?: Promise<Params> };

/**
 * The tabs screen. With `?tab=` it opens that tab straight away, which is how a cashier comes back from adding a
 * round to the bill they were working on. A value that is not a well-formed id is simply no tab.
 */
export default async function TabsPage({ searchParams }: Props = {}) {
  await requireStaffRoute("tabs");
  const params = searchParams ? await searchParams : undefined;
  const tab = typeof params?.tab === "string" && UUID.test(params.tab) ? params.tab : undefined;
  return (
    <div className="qs-page qtb-page">
      <TabsWorkspace {...(tab ? { initialTabId: tab } : {})} />
    </div>
  );
}
