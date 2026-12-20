import { newId } from '@/lib/id';
import { db, type PlascoDb } from './dexie';
import { PRICE_HISTORY_LIMIT } from './maintenance';
import type { ID, PriceChange } from './types';

export type PriceField = PriceChange['field'];

export interface PriceDiff {
  field: PriceField;
  oldValue: number;
  newValue: number;
}

/**
 * Pure comparison so the same rule can be tested and reused by bulk updates.
 *
 * Only wholesale can be cleared with an explicit `undefined` (the product form
 * always carries that key). Buy/retail are never cleared: an explicit
 * `undefined` there means "no change", matching `updateProduct` storing the
 * existing value. A missing key always means "the caller doesn't carry this
 * field" (price lists, undo journals) and stays untouched.
 */
export function diffPrices(
  previous: { buyPrice: number; retailPrice: number; wholesalePrice?: number },
  next: { buyPrice?: number; retailPrice?: number; wholesalePrice?: number },
): PriceDiff[] {
  const diffs: PriceDiff[] = [];
  const pairs: Array<[PriceField, boolean, number | undefined, number | undefined]> = [
    ['buy', next.buyPrice !== undefined, previous.buyPrice, next.buyPrice],
    ['retail', next.retailPrice !== undefined, previous.retailPrice, next.retailPrice],
    ['wholesale', 'wholesalePrice' in next, previous.wholesalePrice, next.wholesalePrice],
  ];
  for (const [field, carried, before, after] of pairs) {
    if (!carried) continue;
    const oldValue = before ?? 0;
    const newValue = after ?? 0;
    if (oldValue !== newValue) diffs.push({ field, oldValue, newValue });
  }
  return diffs;
}

/** Must run inside the same transaction as the product update. */
export async function writePriceChanges(
  target: PlascoDb,
  productId: ID,
  diffs: readonly PriceDiff[],
  reason?: string,
): Promise<void> {
  if (diffs.length === 0) return;
  const at = Date.now();
  await target.priceChanges.bulkAdd(
    diffs.map((d) => ({
      id: newId(),
      productId,
      field: d.field,
      oldValue: d.oldValue,
      newValue: d.newValue,
      at,
      reason,
    })),
  );
  // Bound the audit trail inside the same transaction. The oldest rows go;
  // current prices live on the product row, so no stock or price is lost.
  const count = await target.priceChanges.count();
  if (count > PRICE_HISTORY_LIMIT) {
    const stale = await target.priceChanges
      .orderBy('at')
      .reverse()
      .offset(PRICE_HISTORY_LIMIT)
      .primaryKeys();
    await target.priceChanges.bulkDelete(stale);
  }
}

export async function listPriceChanges(
  productId: ID,
  target: PlascoDb = db,
): Promise<PriceChange[]> {
  const rows = await target.priceChanges.where('productId').equals(productId).toArray();
  return rows.sort((a, b) => b.at - a.at);
}
