import { db as defaultDb, type PlascoDb } from './dexie';

/** Recent price history is useful; a decade of it is only backup weight. */
export const PRICE_HISTORY_LIMIT = 50_000;

/** Deletes the oldest price changes beyond the retention window. */
export async function prunePriceHistory(
  target: PlascoDb = defaultDb,
  keep: number = PRICE_HISTORY_LIMIT,
): Promise<number> {
  return target.transaction('rw', target.priceChanges, async () => {
    const count = await target.priceChanges.count();
    if (count <= keep) return 0;
    const stale = await target.priceChanges.orderBy('at').reverse().offset(keep).primaryKeys();
    await target.priceChanges.bulkDelete(stale);
    return stale.length;
  });
}

export interface DataFootprint {
  movements: number;
  priceChanges: number;
  imports: number;
  photos: number;
}

export async function dataFootprint(target: PlascoDb = defaultDb): Promise<DataFootprint> {
  const [movements, priceChanges, imports, photos] = await Promise.all([
    target.movements.count(),
    target.priceChanges.count(),
    target.imports.count(),
    target.photos.count(),
  ]);
  return { movements, priceChanges, imports, photos };
}
