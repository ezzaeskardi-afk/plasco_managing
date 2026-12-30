import { Database, Download, FileSpreadsheet, HardDrive, History, Undo2, Upload } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { Panel } from '@/components/common/Kpi';
import { Button } from '@/components/ui/button';
import { Label } from '@/components/ui/input';
import { Select } from '@/components/ui/misc';
import { createBackup, restoreBackup, BackupInvalidError } from '@/db/backup';
import { db } from '@/db/dexie';
import { listImportBatches } from '@/db/imports';
import {
  dataFootprint,
  prunePriceHistory,
  type DataFootprint,
} from '@/db/maintenance';
import { listBrands, listCategories, listDeletedProducts, listLocations, listProducts, listStockLevels } from '@/db/repos';
import {
  isStorageFullError,
  readPersistState,
  requestPersist,
  type PersistState,
} from '@/app/persistStorage';
import { formatJalali, formatQty } from '@/domain/format';
import { fa } from '@/i18n/fa';
import { toastError, toastSuccess } from '@/lib/toast';
import { useSettings } from '@/app/settings-context';
import { ImportWizard } from './ImportWizard';
import { buildCsv, buildWorkbook, saveBlob } from './spreadsheet';
import { confirmAndUndoImport } from './undoImport';

function stamp(): string {
  return new Date().toISOString().slice(0, 10);
}

/** Turns a backup error code into the sentence the shopkeeper needs. */
function backupErrorText(detail?: string): string | undefined {
  switch (detail) {
    case 'backup-too-large':
      return fa.importexport.backupTooLarge;
    case 'data-json-too-large':
      return fa.importexport.dataTooLarge;
    case 'photo-too-large':
      return fa.importexport.photoTooLarge;
    case 'too-many-photos':
      return fa.importexport.tooManyPhotos;
    case 'photos-too-large':
      return fa.importexport.photosTooLarge;
    case 'photo-unreadable':
      return fa.importexport.photoUnreadable;
    case 'password-required':
      return fa.importexport.passwordRequired;
    case 'password-wrong':
    case 'not-encrypted':
      return fa.importexport.passwordWrong;
    case 'crypto-unavailable':
      return fa.importexport.cryptoUnavailable;
    case 'encrypted-truncated':
    case 'encrypted-header-invalid':
      return fa.importexport.encryptedDamaged;
    default:
      return detail;
  }
}

export function DataPage() {
  const { settings, update, costVisible } = useSettings();
  const [busy, setBusy] = useState(false);
  const [mode, setMode] = useState<'replace' | 'merge'>('replace');
  const [usage, setUsage] = useState<{ used: number; quota: number } | null>(null);
  const [persistState, setPersistState] = useState<PersistState | null>(null);
  const [backupPassword, setBackupPassword] = useState('');
  const [restorePassword, setRestorePassword] = useState('');
  const [footprint, setFootprint] = useState<DataFootprint | null>(null);

  const refreshFootprint = async () => setFootprint(await dataFootprint());

  const askPersist = async () => {
    const state = await requestPersist();
    setPersistState(state);
    if (state === 'granted') toastSuccess(fa.settings.persistDone);
  };
  const batches = useLiveQuery(() => listImportBatches(5), []);

  useEffect(() => {
    void (async () => {
      if (navigator.storage?.estimate) {
        const estimate = await navigator.storage.estimate();
        setUsage({ used: estimate.usage ?? 0, quota: estimate.quota ?? 0 });
      }
      setPersistState(await readPersistState());
      setFootprint(await dataFootprint());
    })();
  }, []);

  const exportData = async (kind: 'xlsx' | 'csv') => {
    setBusy(true);
    try {
      const [products, deletedProducts, levels, locations, brands, categories] = await Promise.all([
        listProducts(),
        listDeletedProducts(),
        listStockLevels(),
        listLocations(),
        listBrands(),
        listCategories(),
      ]);
      const brandMap = new Map(brands.map((b) => [b.id, b.name]));
      const categoryMap = new Map(categories.map((c) => [c.id, c.name]));
      const locationMap = new Map(locations.map((l) => [l.id, l.name]));
      const totals = new Map<string, number>();
      for (const level of levels) totals.set(level.productId, (totals.get(level.productId) ?? 0) + level.qty);

      // The export is a file an employee could carry away, so with the cost lock
      // on the two cost columns are left out entirely (the headers drop with them).
      const costColumns = costVisible;
      const columns = fa.importexport.exportColumns;
      const productHeader = [
        columns.code,
        columns.name,
        columns.variant,
        columns.brand,
        columns.category,
        columns.barcodes,
        columns.packSize,
        ...(costColumns ? [columns.buyPrice] : []),
        columns.retailPrice,
        columns.wholesalePrice,
        columns.minStock,
        columns.totalQty,
        ...(costColumns ? [columns.stockValue] : []),
      ];
      const productRows = products.map((product) => [
        product.code,
        product.name,
        product.variant ?? '',
        product.brandId ? (brandMap.get(product.brandId) ?? '') : '',
        product.categoryId ? (categoryMap.get(product.categoryId) ?? '') : '',
        product.barcodes.join(' '),
        product.packSize,
        ...(costColumns ? [product.buyPrice] : []),
        product.retailPrice,
        product.wholesalePrice ?? '',
        product.minStock ?? '',
        totals.get(product.id) ?? 0,
        ...(costColumns ? [(totals.get(product.id) ?? 0) * product.buyPrice] : []),
      ]);

      const levelHeader = [
        columns.levelCode,
        columns.levelName,
        columns.location,
        columns.bin,
        columns.qty,
      ];
      // Deleted products can still hold a level; the level sheet must name them
      // instead of printing blank code/name rows.
      const productMap = new Map(
        [...products, ...deletedProducts].map((product) => [product.id, product]),
      );
      const locationSort = new Map(locations.map((l) => [l.id, l.sort]));
      const levelRows = levels
        .filter((level) => level.qty !== 0)
        .map((level) => ({
          code: productMap.get(level.productId)?.code ?? '',
          name: productMap.get(level.productId)?.name ?? '',
          location: locationMap.get(level.locationId) ?? '',
          locationSort: locationSort.get(level.locationId) ?? Number.MAX_SAFE_INTEGER,
          bin: level.bin ?? '',
          qty: level.qty,
        }))
        .sort(
          (a, b) =>
            a.code.localeCompare(b.code, 'en', { numeric: true }) ||
            a.locationSort - b.locationSort ||
            a.bin.localeCompare(b.bin, 'fa'),
        )
        .map((row) => [row.code, row.name, row.location, row.bin, row.qty]);

      if (kind === 'xlsx') {
        const stampDate = formatJalali(Date.now());
        const shop = settings.shopName.trim() || fa.app.defaultShopName;
        const sheetTitle = (name: string) => `${name} — ${shop} — ${stampDate}`;
        const blob = await buildWorkbook([
          {
            name: fa.importexport.sheetProducts,
            title: sheetTitle(fa.importexport.sheetProducts),
            header: productHeader,
            rows: productRows,
          },
          {
            name: fa.importexport.sheetLevels,
            title: sheetTitle(fa.importexport.sheetLevels),
            header: levelHeader,
            rows: levelRows,
          },
        ]);
        const saved = await saveBlob(blob, `plasco-products-${stamp()}.xlsx`);
        if (saved !== 'cancelled') toastSuccess(fa.importexport.exportExcel);
      } else {
        const blob = buildCsv(productHeader, productRows);
        const saved = await saveBlob(blob, `plasco-products-${stamp()}.csv`);
        if (saved !== 'cancelled') toastSuccess(fa.importexport.exportCsv);
      }
    } catch (error) {
      toastError(fa.errors.title, error instanceof Error ? error.message : undefined);
    } finally {
      setBusy(false);
    }
  };

  const backup = async () => {
    setBusy(true);
    try {
      const password = backupPassword.trim() || undefined;
      const { blob, summary } = await createBackup(db, { password });
      const saved = await saveBlob(blob, `plasco-backup-${stamp()}.zip`);
      // Closing the share sheet means the file never left the device: do not
      // stamp «آخرین بکاپ» or claim success.
      if (saved === 'cancelled') return;
      await update({ lastBackupAt: Date.now() });
      setBackupPassword('');
      toastSuccess(
        fa.importexport.backupCreate,
        `${fa.importexport.backupCreatedSummary
          .replace('{products}', formatQty(summary.products))
          .replace('{kb}', formatQty(Math.round(summary.bytes / 1024)))}${password ? ` · ${fa.importexport.backupPassword}` : ''}`,
      );
    } catch (error) {
      const detail =
        error instanceof BackupInvalidError
          ? backupErrorText(error.detail)
          : isStorageFullError(error)
            ? fa.importexport.storageFull
            : error instanceof Error
              ? error.message
              : undefined;
      toastError(fa.errors.backupFailed, detail);
    } finally {
      setBusy(false);
    }
  };

  const restore = async (file: File) => {
    if (busy) return;
    if (mode === 'replace' && !window.confirm(fa.importexport.replaceConfirm)) return;
    setBusy(true);
    try {
      const outcome = await restoreBackup(file, mode, db, {
        password: restorePassword.trim() || undefined,
      });
      setRestorePassword('');
      toastSuccess(
        fa.importexport.restoreDone,
        fa.importexport.restoreSummary
          .replace('{products}', formatQty(outcome.products))
          .replace('{movements}', formatQty(outcome.movements)),
      );
      if (outcome.renumbered > 0) {
        toastSuccess(
          fa.importexport.renumbered.replace('{count}', formatQty(outcome.renumbered)),
        );
      }
      if (outcome.barcodeConflicts > 0) {
        toastSuccess(
          fa.importexport.barcodeConflicts.replace('{count}', formatQty(outcome.barcodeConflicts)),
        );
      }
      await refreshFootprint();
    } catch (error) {
      if (isStorageFullError(error)) {
        toastError(fa.importexport.restoreFailed, fa.importexport.storageFull);
      } else if (error instanceof BackupInvalidError) {
        toastError(fa.importexport.invalidBackup, backupErrorText(error.detail));
      } else {
        toastError(
          fa.importexport.restoreFailed,
          error instanceof Error ? error.message : undefined,
        );
      }
    } finally {
      setBusy(false);
    }
  };

  const prunePrices = async () => {
    if (busy) return;
    if (!window.confirm(fa.importexport.prunePricesConfirm)) return;
    setBusy(true);
    try {
      const removed = await prunePriceHistory(db);
      await refreshFootprint();
      if (removed > 0) {
        toastSuccess(fa.importexport.prunePricesDone.replace('{count}', formatQty(removed)));
      } else {
        toastSuccess(fa.importexport.prunePricesNone);
      }
    } catch (error) {
      toastError(fa.errors.title, error instanceof Error ? error.message : undefined);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="mx-auto max-w-[860px] pb-10">
      <Panel className="mb-6">
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <FileSpreadsheet className="size-5 text-basin" />
          {fa.importexport.importTitle}
        </h2>
        <ImportWizard />
      </Panel>

      <Panel className="mb-6">
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <History className="size-5 text-basin" />
          {fa.importexport.historyTitle}
        </h2>
        {!batches || batches.length === 0 ? (
          <p className="text-crate">{fa.importexport.historyEmpty}</p>
        ) : (
          <ul className="space-y-2">
            {batches.map((batch) => (
              <li
                key={batch.id}
                className="flex flex-wrap items-center gap-2 rounded-card border border-line bg-paper p-3"
              >
                <div className="min-w-0 flex-1">
                  <p className="truncate text-ink">
                    {batch.fileName || fa.importexport.fileNameUnnamed}
                  </p>
                  <p className="text-[0.8rem] text-crate">
                    {formatJalali(batch.createdAt)} ·{' '}
                    {fa.importexport.historyLine
                      .replace('{created}', formatQty(batch.created))
                      .replace('{updated}', formatQty(batch.updated))
                      .replace('{movements}', formatQty(batch.movements))}
                  </p>
                </div>
                {batch.undoneAt ? (
                  <span className="text-[0.8rem] text-crate">{fa.importexport.historyUndone}</span>
                ) : (
                  <div className="flex flex-col items-end gap-1">
                    {batch.partialUndoAt ? (
                      <span className="text-[0.8rem] text-low">
                        {fa.importexport.historyPartial.replace('{count}', formatQty(batch.partialRows ?? 0))}
                      </span>
                    ) : null}
                    <Button
                      size="sm"
                      variant="secondary"
                      onClick={() => void confirmAndUndoImport(batch.id)}
                    >
                      <Undo2 className="size-4" />
                      {batch.partialUndoAt ? fa.importexport.undoRemaining : fa.actions.undo}
                    </Button>
                  </div>
                )}
              </li>
            ))}
          </ul>
        )}
      </Panel>

      <Panel className="mb-6">
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <Download className="size-5 text-basin" />
          {fa.importexport.exportTitle}
        </h2>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => void exportData('xlsx')}>
            {fa.importexport.exportExcel}
          </Button>
          <Button variant="secondary" disabled={busy} onClick={() => void exportData('csv')}>
            {fa.importexport.exportCsv}
          </Button>
        </div>
      </Panel>

      <Panel className="mb-6">
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <Database className="size-5 text-basin" />
          {fa.importexport.backupTitle}
        </h2>
        <p className="mb-3 text-crate">{fa.importexport.backupHint}</p>
        <p className="mb-3 text-[0.9rem] text-crate">
          {fa.importexport.lastBackup}:{' '}
          {settings.lastBackupAt ? formatJalali(settings.lastBackupAt) : fa.importexport.never}
        </p>
        <div className="mb-3">
          <Label htmlFor="backup-password">{fa.importexport.backupPassword}</Label>
          <input
            id="backup-password"
            type="password"
            autoComplete="new-password"
            value={backupPassword}
            onChange={(event) => setBackupPassword(event.target.value)}
            className="min-h-12 w-full rounded-input border border-line bg-paper px-3 text-ink"
          />
          <p className="mt-1 text-[0.8rem] text-crate">{fa.importexport.backupPasswordHint}</p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button disabled={busy} onClick={() => void backup()}>
            <Download className="size-5" />
            {fa.importexport.backupCreate}
          </Button>
        </div>

        <div className="mt-6 border-t border-line pt-4">
          <Label>{fa.importexport.restoreMode}</Label>
          <Select
            value={mode}
            onValueChange={(value) => setMode(value as 'replace' | 'merge')}
            options={[
              { value: 'merge', label: fa.importexport.modeMerge },
              { value: 'replace', label: fa.importexport.modeReplace },
            ]}
          />
          {mode === 'replace' ? (
            <p className="mt-1 text-[0.8rem] text-low">{fa.importexport.replaceHint}</p>
          ) : null}
          <div className="mt-3">
            <Label htmlFor="restore-password">{fa.importexport.restorePassword}</Label>
            <input
              id="restore-password"
              type="password"
              autoComplete="current-password"
              value={restorePassword}
              onChange={(event) => setRestorePassword(event.target.value)}
              className="min-h-12 w-full rounded-input border border-line bg-paper px-3 text-ink"
            />
            <p className="mt-1 text-[0.8rem] text-crate">{fa.importexport.restorePasswordHint}</p>
          </div>
          <input
            id="restore-file"
            type="file"
            accept=".zip,.plsc,application/zip,application/x-zip-compressed,application/octet-stream"
            className="sr-only"
            onChange={(event) => {
              const file = event.target.files?.[0];
              if (file) void restore(file);
              event.target.value = '';
            }}
          />
          <Button asChild variant="secondary" className="mt-3" disabled={busy}>
            <label
              htmlFor="restore-file"
              aria-disabled={busy}
              className={busy ? 'pointer-events-none opacity-50' : 'cursor-pointer'}
            >
              <Upload className="size-5" />
              {fa.importexport.restore}
            </label>
          </Button>
        </div>
      </Panel>

      <Panel className="mb-6">
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <Database className="size-5 text-basin" />
          {fa.importexport.maintenanceTitle}
        </h2>
        <p className="mb-3 text-crate">{fa.importexport.maintenanceHint}</p>
        {footprint ? (
          <p className="mb-3 text-[0.9rem] text-crate">
            {fa.importexport.priceHistoryCount.replace(
              '{count}',
              formatQty(footprint.priceChanges),
            )}
          </p>
        ) : null}
        <Button variant="secondary" disabled={busy} onClick={() => void prunePrices()}>
          {fa.importexport.prunePrices}
        </Button>
      </Panel>

      <Panel>
        <h2 className="mb-3 flex items-center gap-2 text-title font-bold text-ink">
          <HardDrive className="size-5 text-basin" />
          {fa.settings.storage}
        </h2>
        {usage ? (
          <p className="tnum text-crate">
            {formatQty(Math.round(usage.used / 1024 / 1024))} MB ·{' '}
            {formatQty(Math.round(usage.quota / 1024 / 1024))} MB
          </p>
        ) : (
          <p className="text-crate">{fa.common.unknown}</p>
        )}
        {persistState === 'best-effort' ? (
          <Button variant="secondary" className="mt-3" onClick={() => void askPersist()}>
            {fa.settings.persist}
          </Button>
        ) : null}
      </Panel>
    </div>
  );
}
