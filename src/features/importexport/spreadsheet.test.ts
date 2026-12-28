import * as ExcelJS from 'exceljs';
import { strFromU8, unzipSync } from 'fflate';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildWorkbook, readTableFile, saveBlob } from './spreadsheet';

function readBlob(blob: Blob): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result as ArrayBuffer);
    reader.onerror = () => reject(reader.error);
    reader.readAsArrayBuffer(blob);
  });
}

/** jsdom's File has no arrayBuffer(); give it the same bytes exceljs would receive. */
function fileFromBlob(blob: Blob, name: string): File {
  const file = new File([blob], name, { type: blob.type });
  Object.defineProperty(file, 'arrayBuffer', { value: () => readBlob(blob) });
  return file;
}

async function loadWorkbook(blob: Blob): Promise<ExcelJS.Workbook> {
  const workbook = new ExcelJS.Workbook();
  await workbook.xlsx.load(await readBlob(blob));
  return workbook;
}

describe('buildWorkbook', () => {
  it('writes a titled RTL table with a frozen header, brand styling and number formats', async () => {
    const title = 'کالاها — پلاسکو منیجینگ — ۱۴۰۵/۷/۲۸';
    const blob = await buildWorkbook([
      {
        name: 'کالاها',
        title,
        header: ['کد', 'نام', 'قیمت خرید', 'موجودی'],
        rows: [
          ['P-00001', 'ظرف غذای بزرگ', 125000, 12],
          ['P-00002', 'سبد لباس', 0, 0],
        ],
      },
    ]);

    const workbook = await loadWorkbook(blob);
    const sheet = workbook.getWorksheet('کالاها');
    expect(sheet).toBeTruthy();
    if (!sheet) return;

    expect(sheet.getCell('A1').value).toBe(title);

    const headerCell = sheet.getCell('A2');
    expect(headerCell.value).toBe('کد');
    expect(headerCell.font?.bold).toBe(true);
    expect(headerCell.font?.color?.argb).toBe('FFFFFFFF');
    expect(headerCell.fill).toMatchObject({ type: 'pattern', fgColor: { argb: 'FF0B7285' } });

    expect(sheet.getCell('A3').value).toBe('P-00001');
    const priceCell = sheet.getCell('C3');
    expect(priceCell.value).toBe(125000);
    expect(priceCell.numFmt).toBe('#,##0');
    expect(sheet.getCell('D4').numFmt).toBe('#,##0');

    const view = sheet.views[0] as { rightToLeft?: boolean; state?: string; ySplit?: number };
    expect(view.rightToLeft).toBe(true);
    expect(view.state).toBe('frozen');
    expect(view.ySplit).toBe(2);

    expect(sheet.getColumn(2).width ?? 0).toBeGreaterThanOrEqual(10);

    const zip = unzipSync(new Uint8Array(await readBlob(blob)));
    const xml = strFromU8(zip['xl/tables/table1.xml'] ?? new Uint8Array());
    expect(xml).toContain('displayName="Table1"');
    expect(xml).toContain('ref="A2:D4"');
    expect(xml).toContain('autoFilter');
  });

  it('still writes a styled header when the sheet has no rows', async () => {
    const blob = await buildWorkbook([{ name: 'موجودی', header: ['موجودی'], rows: [] }]);
    const workbook = await loadWorkbook(blob);
    const sheet = workbook.getWorksheet('موجودی');
    expect(sheet?.getCell('A1').value).toBe('موجودی');
    expect(sheet?.getCell('A1').fill).toMatchObject({ fgColor: { argb: 'FF0B7285' } });
    const zip = unzipSync(new Uint8Array(await readBlob(blob)));
    expect(zip['xl/tables/table1.xml']).toBeUndefined();
  });
});

describe('readTableFile', () => {
  it('round-trips the titled workbook the app exports', async () => {
    const header = ['کد', 'نام', 'قیمت خرید', 'موجودی'];
    const blob = await buildWorkbook([
      {
        name: 'کالاها',
        title: 'کالاها — پلاسکو منیجینگ — ۱۴۰۵/۷/۲۸',
        header,
        rows: [
          ['P-00001', 'ظرف غذای بزرگ', '125000', '12'],
          ['P-00002', 'سبد لباس', '0', '0'],
        ],
      },
    ]);

    const table = await readTableFile(fileFromBlob(blob, 'کالاها.xlsx'));
    expect(table.headers).toEqual(header);
    expect(table.rows).toHaveLength(2);
    expect(table.rows[0]).toEqual({
      کد: 'P-00001',
      نام: 'ظرف غذای بزرگ',
      'قیمت خرید': '125000',
      موجودی: '12',
    });
  });

  it('skips a merged title and de-duplicates repeated headers', async () => {
    const workbook = new ExcelJS.Workbook();
    const sheet = workbook.addWorksheet('گزارش');
    sheet.mergeCells(1, 1, 1, 3);
    sheet.getCell(1, 1).value = 'گزارش کالاها';
    sheet.getRow(2).values = ['نام', 'نام', 'کد'];
    sheet.getRow(3).values = ['ظرف', 'سبد', 'P-1'];
    const blob = new Blob([(await workbook.xlsx.writeBuffer()) as unknown as BlobPart]);

    const table = await readTableFile(fileFromBlob(blob, 'گزارش.xlsx'));
    expect(table.headers).toEqual(['نام', 'نام ۲', 'کد']);
    expect(table.rows).toEqual([{ نام: 'ظرف', 'نام ۲': 'سبد', کد: 'P-1' }]);
  });

  it('reads a CSV with a BOM when Blob.text is unavailable (older iOS Safari)', async () => {
    const file = new File(['\uFEFFنام,قیمت\r\nظرف غذا,۱۲۵۰۰۰\r\n'], 'list.csv', {
      type: 'text/csv',
    });
    Object.defineProperty(file, 'text', { value: undefined });

    const table = await readTableFile(file);
    expect(table.headers).toEqual(['نام', 'قیمت']);
    expect(table.rows).toEqual([{ نام: 'ظرف غذا', قیمت: '۱۲۵۰۰۰' }]);
  });

  it('reads an xlsx when Blob.arrayBuffer is unavailable (older iOS Safari)', async () => {
    const blob = await buildWorkbook([
      { name: 'کالاها', header: ['نام'], rows: [['ظرف غذا']] },
    ]);
    const file = new File([new Uint8Array(await readBlob(blob))], 'کالاها.xlsx');
    Object.defineProperty(file, 'arrayBuffer', { value: undefined });

    const table = await readTableFile(file);
    expect(table.headers).toEqual(['نام']);
    expect(table.rows).toEqual([{ نام: 'ظرف غذا' }]);
  });
});

describe('saveBlob', () => {
  const nav = navigator as Navigator & {
    share?: (data: { files: File[]; title?: string }) => Promise<void>;
    canShare?: (data: { files?: File[] }) => boolean;
  };
  const createDescriptor = Object.getOwnPropertyDescriptor(URL, 'createObjectURL');
  const revokeDescriptor = Object.getOwnPropertyDescriptor(URL, 'revokeObjectURL');

  function stubShare(share: typeof nav.share, canShare = true) {
    Object.defineProperty(nav, 'share', { value: share, configurable: true, writable: true });
    Object.defineProperty(nav, 'canShare', {
      value: () => canShare,
      configurable: true,
      writable: true,
    });
  }

  function stubDownload() {
    const create = vi.fn(() => 'blob:plasco');
    const revoke = vi.fn();
    Object.defineProperty(URL, 'createObjectURL', {
      value: create,
      configurable: true,
      writable: true,
    });
    Object.defineProperty(URL, 'revokeObjectURL', {
      value: revoke,
      configurable: true,
      writable: true,
    });
    let connectedAtClick = false;
    let downloadName = '';
    const click = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(function (this: HTMLAnchorElement) {
        connectedAtClick = this.isConnected;
        downloadName = this.download;
      });
    return { create, click, state: () => ({ connectedAtClick, downloadName }) };
  }

  afterEach(() => {
    vi.restoreAllMocks();
    delete (nav as { share?: unknown }).share;
    delete (nav as { canShare?: unknown }).canShare;
    if (createDescriptor) Object.defineProperty(URL, 'createObjectURL', createDescriptor);
    else delete (URL as { createObjectURL?: unknown }).createObjectURL;
    if (revokeDescriptor) Object.defineProperty(URL, 'revokeObjectURL', revokeDescriptor);
    else delete (URL as { revokeObjectURL?: unknown }).revokeObjectURL;
  });

  it('shares the file through the native sheet when the phone supports it', async () => {
    const share = vi.fn().mockResolvedValue(undefined);
    stubShare(share);
    const result = await saveBlob(new Blob(['x'], { type: 'application/zip' }), 'plasco-backup.zip');
    expect(result).toBe('shared');
    const shared = share.mock.calls[0]?.[0] as { files: File[]; title: string };
    expect(shared.files[0]?.name).toBe('plasco-backup.zip');
    expect(shared.files[0]?.type).toBe('application/zip');
    expect(shared.title).toBe('plasco-backup.zip');
  });

  it('treats closing the share sheet as a cancel, not as a hidden download', async () => {
    stubShare(vi.fn().mockRejectedValue(new DOMException('cancelled', 'AbortError')));
    const create = vi.fn();
    Object.defineProperty(URL, 'createObjectURL', {
      value: create,
      configurable: true,
      writable: true,
    });
    const result = await saveBlob(new Blob(['x']), 'plasco-products.xlsx');
    expect(result).toBe('cancelled');
    expect(create).not.toHaveBeenCalled();
  });

  it('downloads through an attached anchor when sharing is unavailable', async () => {
    stubShare(vi.fn(), false);
    const download = stubDownload();
    const result = await saveBlob(new Blob(['x']), 'plasco-products.csv');
    expect(result).toBe('downloaded');
    expect(download.create).toHaveBeenCalledTimes(1);
    expect(download.state()).toEqual({ connectedAtClick: true, downloadName: 'plasco-products.csv' });
    expect(document.querySelectorAll('a[download]')).toHaveLength(0);
  });

  it('falls back to the download when the share call itself is refused', async () => {
    stubShare(vi.fn().mockRejectedValue(new DOMException('not allowed', 'NotAllowedError')));
    const download = stubDownload();
    const result = await saveBlob(new Blob(['x']), 'plasco-backup.zip');
    expect(result).toBe('downloaded');
    expect(download.click).toHaveBeenCalledTimes(1);
  });
});
