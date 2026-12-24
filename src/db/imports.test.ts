import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { PlascoDb } from '@/db/dexie';
import {
  IMPORT_UNDO_REASON,
  ImportAlreadyUndoneError,
  ImportUndoBlockedError,
  listImportBatches,
  previewImportUndo,
  recordImportBatch,
  revertibleImportRemainders,
  undoImportBatch,
} from '@/db/imports';
import { applyMovement, undoMovement } from '@/db/movements';
import { createProduct, listLocations, softDeleteProduct } from '@/db/repos';
import type { ID } from '@/db/types';
import { newId } from '@/lib/id';
import { buildContext, commitRows, prepareRows, type CommitResult } from '@/features/importexport/importer';

let db: PlascoDb;
let dbIndex = 0;

beforeEach(async () => {
  dbIndex += 1;
  db = new PlascoDb(`test-imports-${dbIndex}`);
  await db.open();
});

afterEach(async () => {
  await db.delete();
});

function requireBatchId(result: CommitResult): ID {
  if (!result.batchId) throw new Error('expected the commit to record a batch');
  return result.batchId;
}

async function firstLocationId(): Promise<ID> {
  const locations = await listLocations(db);
  const id = locations[0]?.id;
  if (!id) throw new Error('expected a seeded location');
  return id;
}

describe('undoImportBatch', () => {
  it('deletes created products, zeroes their opening stock and marks the batch', async () => {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [
        { نام: 'سطل', تعداد: '۳' },
        { نام: 'سبد', تعداد: '۲' },
      ],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );

    const commit = await commitRows(prepared, { fileName: 'list.xlsx' }, db);
    const outcome = await undoImportBatch(requireBatchId(commit), db);

    expect(outcome.productsDeleted).toBe(2);
    expect(outcome.movementsUndone).toBe(2);

    const products = await db.products.toArray();
    expect(products).toHaveLength(2);
    expect(products.every((product) => product.deletedAt != null)).toBe(true);

    // Soft delete only: levels are back to zero through compensating movements.
    const levels = await db.stockLevels.toArray();
    expect(levels).toHaveLength(2);
    expect(levels.every((level) => level.qty === 0)).toBe(true);

    const movements = await db.movements.toArray();
    expect(movements).toHaveLength(4);
    expect(movements.filter((movement) => movement.undoOf != null)).toHaveLength(2);

    expect(await db.importEntries.count()).toBe(0);
    const [batch] = await listImportBatches(5, db);
    expect(batch?.undoneAt).toBeTruthy();
    expect(batch?.fileName).toBe('list.xlsx');
  });

  it('restores the fields the import overwrote and logs the price change', async () => {
    const product = await createProduct(
      { name: 'ظرف غذا', buyPrice: 15_000, retailPrice: 22_000, packSize: 12 },
      db,
    );
    const context = await buildContext(db);
    const prepared = prepareRows([{ نام: 'ظرف غذا', خرده: '۲۵۰۰۰' }], { name: 'نام', retail: 'خرده' }, context);
    const commit = await commitRows(prepared, {}, db);
    expect((await db.products.get(product.id))?.retailPrice).toBe(25_000);

    const outcome = await undoImportBatch(requireBatchId(commit), db);
    expect(outcome.productsRestored).toBe(1);

    const after = await db.products.get(product.id);
    expect(after?.retailPrice).toBe(22_000);
    expect(after?.name).toBe('ظرف غذا');
    expect(after?.packSize).toBe(12);
    expect(after?.deletedAt).toBeUndefined();

    const changes = await db.priceChanges.where('productId').equals(product.id).toArray();
    expect(changes.map((change) => change.newValue).sort()).toEqual([22_000, 25_000]);
    const reverted = changes.find((change) => change.reason === IMPORT_UNDO_REASON);
    expect(reverted?.oldValue).toBe(25_000);
    expect(reverted?.newValue).toBe(22_000);
  });

  it('blocks a field restore whose old code was taken over by another product', async () => {
    const product = await createProduct(
      { name: 'ظرف غذا', buyPrice: 15_000, retailPrice: 22_000, packSize: 12 },
      db,
    );
    const context = await buildContext(db);
    const prepared = prepareRows(
      [{ نام: 'ظرف غذا', کد: 'NEW-1', خرده: '۲۵۰۰۰' }],
      { name: 'نام', code: 'کد', retail: 'خرده' },
      context,
    );
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);
    const oldCode = product.code;
    expect((await db.products.get(product.id))?.code).toBe('NEW-1');

    // Another product takes the freed code before the undo runs: replaying the
    // old value would abort the whole undo on the unique index.
    await createProduct({ name: 'کالای دوم', buyPrice: 1_000, retailPrice: 2_000, code: oldCode }, db);

    const preview = await previewImportUndo(batchId, db);
    expect(preview.undoableRows).toBe(0);
    expect(preview.blockedRows.map((row) => [row.name, row.reason])).toEqual([
      ['ظرف غذا', 'code-taken'],
    ]);

    await expect(undoImportBatch(batchId, db)).rejects.toBeInstanceOf(ImportUndoBlockedError);
    expect((await db.products.get(product.id))?.retailPrice).toBe(25_000);
  });

  it('refuses to undo once the imported stock has been used', async () => {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [{ نام: 'سطل', تعداد: '۱۰' }],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);

    const products = await db.products.toArray();
    const product = products[0];
    if (!product) throw new Error('expected the imported product');
    await applyMovement({ productId: product.id, locationId, type: 'sale', qty: -4 }, db);

    const preview = await previewImportUndo(batchId, db);
    // The opening movement needs 10 pieces and only 6 are left; the product row
    // is stuck with it. Nothing at all can be reverted, so the undo refuses.
    expect(preview.undoableRows).toBe(0);
    expect(preview.plannedRows).toEqual([]);
    expect(preview.blockedRows.map((row) => [row.name, row.reason])).toEqual([
      ['سطل', 'stock-used'],
      ['سطل', 'holds-stock'],
    ]);
    expect(preview.blockedRows[0]?.qty).toBe(4);
    expect(preview.blockedRows[0]?.locationName).toBeTruthy();

    await expect(undoImportBatch(batchId, db)).rejects.toBeInstanceOf(ImportUndoBlockedError);

    // Nothing was touched: the sale stays and the batch is still undoable in theory.
    expect((await db.stockLevels.get([product.id, locationId]))?.qty).toBe(6);
    const stored = await db.imports.get(batchId);
    expect(stored?.undoneAt).toBeUndefined();
    expect(stored?.partialUndoAt).toBeUndefined();
    // The created product plus its opening movement both stay in the journal.
    expect(await db.importEntries.count()).toBe(2);
  });

  it('reverts the rows it can and leaves the used ones for later', async () => {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [
        { نام: 'سطل', تعداد: '۱۰' },
        { نام: 'سبد', تعداد: '۵' },
      ],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);

    const products = await db.products.toArray();
    const bucket = products.find((product) => product.name === 'سطل');
    const basket = products.find((product) => product.name === 'سبد');
    if (!bucket || !basket) throw new Error('expected both imported products');
    // Four of the ten buckets were sold after the import.
    await applyMovement({ productId: bucket.id, locationId, type: 'sale', qty: -4 }, db);

    const preview = await previewImportUndo(batchId, db);
    // The basket's movement and its product row revert; the bucket's two stay.
    expect(preview.undoableRows).toBe(2);
    expect(preview.plannedRows.map((row) => [row.name, row.kind, row.qty])).toEqual([
      ['سبد', 'movement', 5],
      ['سبد', 'product-created', 0],
    ]);
    expect(preview.plannedRows[0]?.locationName).toBeTruthy();
    expect(preview.blockedRows.map((row) => [row.name, row.reason])).toEqual([
      ['سطل', 'stock-used'],
      ['سطل', 'holds-stock'],
    ]);
    expect(preview.blockedRows[0]?.qty).toBe(4);
    expect(preview.blockedRows[0]?.name).toBe('سطل');

    const outcome = await undoImportBatch(batchId, db);
    expect(outcome.partial).toBe(true);
    expect(outcome.movementsUndone).toBe(1);
    expect(outcome.productsDeleted).toBe(1);
    expect(outcome.rowsLeft).toBe(2);

    expect((await db.stockLevels.get([basket.id, locationId]))?.qty).toBe(0);
    expect((await db.products.get(basket.id))?.deletedAt).toBeTruthy();
    expect((await db.stockLevels.get([bucket.id, locationId]))?.qty).toBe(6);
    expect((await db.products.get(bucket.id))?.deletedAt).toBeUndefined();

    const stored = await db.imports.get(batchId);
    expect(stored?.undoneAt).toBeUndefined();
    expect(stored?.partialUndoAt).toBeTruthy();
    expect(stored?.partialRows).toBe(2);
    expect(await db.importEntries.count()).toBe(2);

    // Four more buckets arrive: the rows that stayed behind can now go too.
    await applyMovement({ productId: bucket.id, locationId, type: 'receive', qty: 4 }, db);
    const finished = await undoImportBatch(batchId, db);
    expect(finished.partial).toBe(false);
    expect(finished.movementsUndone).toBe(1);
    expect(finished.productsDeleted).toBe(1);
    expect((await db.stockLevels.get([bucket.id, locationId]))?.qty).toBe(0);
    expect((await db.products.get(bucket.id))?.deletedAt).toBeTruthy();
    expect((await db.imports.get(batchId))?.undoneAt).toBeTruthy();
    expect(await db.importEntries.count()).toBe(0);
  });

  it('keeps a created product whose sold-out opening movement still waits', async () => {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [{ نام: 'سطل', تعداد: '۱۰' }],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);

    const product = (await db.products.toArray())[0];
    if (!product) throw new Error('expected the imported product');
    // Everything was sold again: the shelf is back at zero, but the opening
    // movement still waits, so deleting the product would hide that row.
    await applyMovement({ productId: product.id, locationId, type: 'sale', qty: -10 }, db);

    const preview = await previewImportUndo(batchId, db);
    expect(preview.undoableRows).toBe(0);
    expect(preview.blockedRows.map((row) => [row.name, row.reason, row.qty])).toEqual([
      ['سطل', 'stock-used', 10],
      ['سطل', 'holds-stock', 0],
    ]);

    await expect(undoImportBatch(batchId, db)).rejects.toBeInstanceOf(ImportUndoBlockedError);
    expect((await db.products.get(product.id))?.deletedAt).toBeUndefined();
  });

  it('closes the batch without refusing when every row was already undone by hand', async () => {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [{ نام: 'سطل', تعداد: '۱۰' }],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);
    const product = (await db.products.toArray())[0];
    const movement = (await db.movements.toArray())[0];
    if (!product || !movement) throw new Error('expected the imported product and movement');

    // The shopkeeper reverses the opening movement in the movements list and
    // deletes the product by hand: nothing is left for the batch undo to do.
    await undoMovement(movement.id, db);
    await softDeleteProduct(product.id, db);

    const preview = await previewImportUndo(batchId, db);
    expect(preview.entries).toBe(2);
    expect(preview.undoableRows).toBe(0);
    expect(preview.plannedRows).toEqual([]);
    expect(preview.blockedRows).toEqual([]);

    const outcome = await undoImportBatch(batchId, db);
    expect(outcome).toMatchObject({
      partial: false,
      movementsUndone: 0,
      productsDeleted: 0,
      productsRestored: 0,
      brandsDeleted: 0,
      rowsLeft: 0,
      blocked: [],
    });
    expect(await db.importEntries.count()).toBe(0);
    expect((await db.imports.get(batchId))?.undoneAt).toBeTruthy();
    expect((await db.stockLevels.get([product.id, locationId]))?.qty).toBe(0);
    expect((await db.products.get(product.id))?.deletedAt).toBeTruthy();
  });

  it('cannot be undone twice', async () => {
    const context = await buildContext(db);
    const prepared = prepareRows([{ نام: 'لیوان' }], { name: 'نام' }, context);
    const commit = await commitRows(prepared, {}, db);
    const batchId = requireBatchId(commit);

    await undoImportBatch(batchId, db);
    await expect(undoImportBatch(batchId, db)).rejects.toBeInstanceOf(ImportAlreadyUndoneError);
  });

  it('soft-deletes a brand the import introduced once nothing points to it', async () => {
    const context = await buildContext(db);
    const prepared = prepareRows([{ نام: 'سبد', برند: 'شرکت تازه' }], { name: 'نام', brand: 'برند' }, context);
    const commit = await commitRows(prepared, {}, db);

    const brands = await db.brands.toArray();
    expect(brands).toHaveLength(1);
    const brand = brands[0];
    if (!brand) throw new Error('expected the imported brand');

    const outcome = await undoImportBatch(requireBatchId(commit), db);
    expect(outcome.brandsDeleted).toBe(1);
    expect((await db.brands.get(brand.id))?.deletedAt).toBeTruthy();
  });

  it('leaves a shared brand alone when another product still uses it', async () => {
    const context = await buildContext(db);
    const prepared = prepareRows([{ نام: 'سبد', برند: 'شرکت تازه' }], { name: 'نام', brand: 'برند' }, context);
    const commit = await commitRows(prepared, {}, db);

    // Something else started using the brand (a later import or a manual edit).
    await createProduct({ name: 'سبد دوم', brandId: (await db.brands.toArray())[0]?.id, buyPrice: 0, retailPrice: 0, packSize: 1 }, db);

    const outcome = await undoImportBatch(requireBatchId(commit), db);
    expect(outcome.brandsDeleted).toBe(0);
  });
});

describe('import history', () => {
  it('lists batches newest first and keeps only the newest 20', async () => {
    for (let i = 1; i <= 22; i += 1) {
      await recordImportBatch(
        { id: newId(), fileName: `file-${i}.xlsx`, created: i, updated: 0, movements: 0 },
        db,
      );
      // Two imports never share a millisecond in real use; keep the order test honest.
      await new Promise((resolve) => setTimeout(resolve, 2));
    }

    expect(await db.imports.count()).toBe(20);
    const [newest, second] = await listImportBatches(5, db);
    expect(newest?.fileName).toBe('file-22.xlsx');
    expect(second?.fileName).toBe('file-21.xlsx');
  });

  it('records no batch when the commit writes nothing', async () => {
    const context = await buildContext(db);
    const prepared = prepareRows([{ نام: '' }], { name: 'نام' }, context);
    const result = await commitRows(prepared, {}, db);

    expect(result.created).toBe(0);
    expect(result.batchId).toBeNull();
    expect(await db.imports.count()).toBe(0);
  });
});

describe('revertibleImportRemainders', () => {
  /** A two-product import with four buckets sold: the undo has to leave the bucket rows. */
  async function halfUndoneImport(): Promise<{ batchId: ID; bucketId: ID; locationId: ID }> {
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const prepared = prepareRows(
      [
        { نام: 'سطل', تعداد: '۱۰' },
        { نام: 'سبد', تعداد: '۵' },
      ],
      { name: 'نام', quantity: 'تعداد' },
      { ...context, defaultLocationId: locationId },
    );
    const commit = await commitRows(prepared, { fileName: 'انبار.xlsx' }, db);
    const batchId = requireBatchId(commit);

    const bucket = (await db.products.toArray()).find((product) => product.name === 'سطل');
    if (!bucket) throw new Error('expected the imported bucket');
    await applyMovement({ productId: bucket.id, locationId, type: 'sale', qty: -4 }, db);

    const outcome = await undoImportBatch(batchId, db);
    expect(outcome.partial).toBe(true);
    return { batchId, bucketId: bucket.id, locationId };
  }

  it('offers nothing for a fresh import or for one that is still stuck', async () => {
    // A file nobody tried to undo yet belongs in the history list, not in a toast: the
    // shopkeeper must not be asked to revert the delivery they just typed in.
    const locationId = await firstLocationId();
    const context = await buildContext(db);
    const fresh = prepareRows([{ نام: 'لیوان', تعداد: '۳' }], { name: 'نام', quantity: 'تعداد' }, {
      ...context,
      defaultLocationId: locationId,
    });
    await commitRows(fresh, { fileName: 'تازه.xlsx' }, db);
    expect(await revertibleImportRemainders(db)).toEqual([]);

    const { batchId } = await halfUndoneImport();
    // The bucket rows wait: the shelf is four pieces short of what they need.
    expect(await revertibleImportRemainders(db)).toEqual([]);
    expect((await db.imports.get(batchId))?.partialUndoAt).toBeTruthy();
  });

  it('hands the remainder over once a delivery lifts the block', async () => {
    const { batchId, bucketId, locationId } = await halfUndoneImport();

    // The delivery the shopkeeper just recorded: four buckets arrive.
    await applyMovement({ productId: bucketId, locationId, type: 'receive', qty: 4 }, db);

    const ready = await revertibleImportRemainders(db);
    expect(ready).toHaveLength(1);
    // The two rows that stayed behind: the bucket's movement and its product row.
    expect(ready[0]?.rows).toBe(2);
    expect(ready[0]?.batch.id).toBe(batchId);
    expect(ready[0]?.batch.fileName).toBe('انبار.xlsx');

    const finished = await undoImportBatch(batchId, db);
    expect(finished.partial).toBe(false);
    // Nothing is left to offer once the remainder went back too.
    expect(await revertibleImportRemainders(db)).toEqual([]);
  });
});
