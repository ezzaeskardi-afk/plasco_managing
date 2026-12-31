#!/usr/bin/env node
// Checks public/android-update.json against the five version places, the same
// rules the app's UpdateManifest.parse enforces, and the release APK's SHA-256
// and size. `--write` regenerates the build fields from the version files and
// an APK while keeping the existing Persian notes; `--live` also compares the
// manifest and APK URL on GitHub Pages / the GitHub release.
//
// Usage:
//   node scripts/check-android-update.mjs
//   node scripts/check-android-update.mjs --apk <path-to-apk>
//   node scripts/check-android-update.mjs --write --apk <path-to-apk>
//   node scripts/check-android-update.mjs --live
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const manifestPath = join(root, 'public', 'android-update.json');
const liveUrl = 'https://ezzaeskardi-afk.github.io/plasco_managing/android-update.json';
const trustedPrefix = '/ezzaeskardi-afk/plasco_managing/releases/download/';
const trustedHost = 'github.com';
const maxApkBytes = 100 * 1024 * 1024;
const maxNotes = 20;
const maxNoteLength = 500;

const problems = [];
const warnings = [];

function fail(message) {
  console.error(`✗  ${message}`);
  process.exit(2);
}

/** Persian digits, like the app and scripts/pack-dist.mjs. */
function fa(value) {
  return String(value).replace(/\d/g, (d) => '۰۱۲۳۴۵۶۷۸۹'[Number(d)]);
}

function row(ok, text, level = 'critical') {
  const mark = ok ? '✓' : level === 'critical' ? '✗' : '⚠';
  console.log(`${mark}  ${text}`);
  if (!ok) (level === 'critical' ? problems : warnings).push(text);
}

function info(text) {
  console.log(`•  ${text}`);
}

let apkArg = null;
let write = false;
let live = false;
const argv = process.argv.slice(2);
for (let i = 0; i < argv.length; i += 1) {
  const arg = argv[i];
  if (arg === '--apk' || arg.startsWith('--apk=')) {
    apkArg = arg === '--apk' ? (argv[i + 1] ?? null) : arg.slice('--apk='.length);
    if (arg === '--apk') i += 1;
    if (!apkArg) fail('--apk به مسیر فایل APK نیاز دارد.');
  } else if (arg === '--write') {
    write = true;
  } else if (arg === '--live') {
    live = true;
  } else {
    fail(`گزینهٔ ناشناخته: ${arg} (گزینه‌ها: --apk <path>، --write، --live)`);
  }
}

function readText(rel) {
  const full = join(root, rel);
  if (!existsSync(full)) {
    row(false, `${rel} پیدا نشد`);
    return null;
  }
  return readFileSync(full, 'utf8');
}

function readJson(rel) {
  const text = readText(rel);
  if (text == null) return null;
  try {
    return JSON.parse(text);
  } catch (error) {
    row(false, `${rel}: JSON خراب است (${error.message})`);
    return null;
  }
}

function match(text, pattern) {
  return text ? (text.match(pattern)?.[1] ?? null) : null;
}

// ------------------------------------------------------------------ پنج جای نسخه

const pkg = readJson('package.json');
const lock = readJson('package-lock.json');
const versionTs = readText('src/app/version.ts');
const versionKt = readText('android/app/src/main/java/ir/plasco/managing/Version.kt');
const gradleText = readText('android/app/build.gradle.kts');

const packageVersion = typeof pkg?.version === 'string' ? pkg.version : null;
const versionCodeRaw = match(gradleText, /^\s*versionCode\s*=\s*(\d+)\s*$/m);
const versionCode = versionCodeRaw != null ? Number(versionCodeRaw) : null;
const places = [
  ['package.json', packageVersion],
  ['package-lock.json (version)', typeof lock?.version === 'string' ? lock.version : null],
  ['package-lock.json (packages[""].version)', typeof lock?.packages?.['']?.version === 'string' ? lock.packages[''].version : null],
  ['src/app/version.ts', match(versionTs, /export const APP_VERSION\s*=\s*['"]([^'"]+)['"]/)],
  ['android/.../Version.kt', match(versionKt, /const val APP_VERSION\s*=\s*"([^"]+)"/)],
  ['app/build.gradle.kts versionName', match(gradleText, /^\s*versionName\s*=\s*"([^"]+)"/m)],
];
for (const [label, value] of places) {
  row(value != null, `${label}: ${value ?? 'پیدا نشد'}`);
}
const distinctVersions = [...new Set(places.map(([, value]) => value).filter((value) => value != null))];
const versionsMatch = places.every(([, value]) => value != null) && distinctVersions.length === 1;
row(
  versionsMatch,
  versionsMatch
    ? `همهٔ جاهای نسخه یکی است: ${distinctVersions[0]}`
    : `جاهای نسخه یکی نیستند: ${places.map(([label, value]) => `${label}=${value ?? '—'}`).join('، ')}`,
);
row(
  versionCode != null && Number.isInteger(versionCode) && versionCode >= 1 && versionCode <= 2147483647,
  versionCode != null ? `versionCode در build.gradle.kts: ${fa(versionCode)}` : 'versionCode در build.gradle.kts پیدا نشد',
);

// ------------------------------------------------------------------ قواعد مانیفست

function isSha256Hex(value) {
  return typeof value === 'string' && /^[0-9a-f]{64}$/.test(value);
}

/** Port of UpdateManifest.isTrustedApkUrl (Kotlin) so the app and script agree. */
function isTrustedApkUrl(raw) {
  if (typeof raw !== 'string' || !/^https:\/\/github\.com\//i.test(raw)) return false;
  let url;
  try {
    url = new URL(raw);
  } catch {
    return false;
  }
  if (url.protocol !== 'https:' || url.hostname.toLowerCase() !== trustedHost) return false;
  if (url.username || url.password || url.port) return false;
  if (url.search || url.hash) return false;
  const path = url.pathname;
  if (path.includes('%') || path.includes('..') || !path.startsWith(trustedPrefix)) return false;
  const parts = path.slice(trustedPrefix.length).split('/');
  if (parts.length !== 2) return false;
  const [tag, fileName] = parts;
  if (!/^v[0-9A-Za-z][0-9A-Za-z._-]*$/.test(tag)) return false;
  return /^plasco-managing-[0-9A-Za-z][0-9A-Za-z._-]*\.apk$/.test(fileName);
}

function validateManifest(manifest) {
  if (typeof manifest !== 'object' || manifest === null || Array.isArray(manifest)) {
    row(false, 'مانیفست باید یک شیء JSON باشد');
    return;
  }
  const expectedName = versionsMatch ? distinctVersions[0] : packageVersion;
  const manifestCode = manifest.versionCode;
  row(
    Number.isInteger(manifestCode) && manifestCode >= 1 && manifestCode <= 2147483647,
    Number.isInteger(manifestCode) ? `versionCode مانیفست: ${fa(manifestCode)}` : 'versionCode مانیفست باید عدد صحیح مثبت باشد',
  );
  if (versionCode != null) {
    row(manifestCode === versionCode, manifestCode === versionCode
      ? 'versionCode مانیفست با build.gradle.kts یکی است'
      : `versionCode مانیفست (${manifestCode}) با build.gradle.kts (${fa(versionCode)}) یکی نیست`);
  }
  const manifestName = manifest.versionName;
  const nameValid = typeof manifestName === 'string' && manifestName === manifestName.trim() && manifestName.length > 0 && manifestName.length <= 40;
  row(nameValid, nameValid ? `versionName مانیفست: ${manifestName}` : 'versionName مانیفست باید رشتهٔ غیرخالی و حداکثر ۴۰ نویسه باشد');
  if (expectedName != null) {
    row(manifestName === expectedName, manifestName === expectedName
      ? 'versionName مانیفست با نسخهٔ پروژه یکی است'
      : `versionName مانیفست (${manifestName}) با نسخهٔ پروژه (${expectedName}) یکی نیست`);
  }
  const urlValid = isTrustedApkUrl(manifest.apkUrl);
  const expectedUrl = expectedName
    ? `https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v${expectedName}/plasco-managing-${expectedName}.apk`
    : null;
  row(urlValid, urlValid ? 'apkUrl فقط به GitHub Release همین پروژه اشاره می‌کند' : 'apkUrl باید https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v<tag>/plasco-managing-<name>.apk باشد');
  if (urlValid && expectedUrl != null) {
    row(manifest.apkUrl === expectedUrl, manifest.apkUrl === expectedUrl
      ? 'apkUrl با تگ و نام فایل همین نسخه جور است'
      : `apkUrl باید برای این نسخه این باشد: ${expectedUrl}`);
  }
  row(isSha256Hex(manifest.sha256), isSha256Hex(manifest.sha256)
    ? 'sha256: ۶۴ نویسهٔ هگز حروف کوچک'
    : 'sha256 باید ۶۴ نویسهٔ هگز حروف کوچک باشد');
  if (manifest.sizeBytes !== undefined) {
    const size = manifest.sizeBytes;
    const sizeOk = Number.isInteger(size) && size >= 1 && size <= maxApkBytes;
    row(sizeOk, sizeOk ? `sizeBytes: ${fa(size)} بایت` : `sizeBytes باید عدد صحیح بین ۱ و ${fa(maxApkBytes)} باشد`);
  }
  if (manifest.notes !== undefined) {
    const rawNotes = manifest.notes;
    let list = null;
    if (typeof rawNotes === 'string') list = rawNotes.split('\n');
    else if (Array.isArray(rawNotes) && rawNotes.every((note) => typeof note === 'string')) list = rawNotes;
    if (list === null) {
      row(false, 'notes باید رشته یا فهرست رشته‌ها باشد');
    } else {
      const clean = list.map((note) => note.trim()).filter((note) => note.length > 0);
      row(clean.length <= maxNotes, clean.length <= maxNotes
        ? `notes: ${fa(clean.length)} مورد`
        : `notes بیش از ${fa(maxNotes)} مورد است (${fa(clean.length)} مورد)`);
      const tooLong = clean.find((note) => note.length > maxNoteLength);
      row(tooLong === undefined, tooLong === undefined
        ? `طول هر نکتهٔ notes حداکثر ${fa(maxNoteLength)} نویسه است`
        : `یک نکتهٔ notes ${fa(tooLong.length)} نویسه است (حداکثر ${fa(maxNoteLength)})`);
    }
  }
}

// ------------------------------------------------------------------ APK و مانیفست

let apk = null;
let apkPath = null;
if (apkArg == null) {
  if (write) row(false, 'برای --write باید --apk <path> بدهی');
  else info('هش و حجم APK بررسی نشد؛ برای بررسی کامل --apk <path> بده');
} else {
  apkPath = resolve(process.cwd(), apkArg);
  if (!existsSync(apkPath)) {
    row(false, `فایل APK پیدا نشد: ${apkPath}`);
  } else {
    const bytes = readFileSync(apkPath);
    apk = {
      size: statSync(apkPath).size,
      sha256: createHash('sha256').update(bytes).digest('hex'),
    };
  }
}

let manifest = null;
if (write) {
  if (!apk || !versionsMatch || versionCode == null) {
    if (apkArg != null) row(false, 'بازنویسی مانیفست انجام نشد: نسخه‌ها یا APK کامل نیست');
  } else {
    let existing = null;
    if (existsSync(manifestPath)) {
      try {
        existing = JSON.parse(readFileSync(manifestPath, 'utf8'));
      } catch (error) {
        row(false, `مانیفست فعلی JSON سالم ندارد؛ بازنویسی بدون notes ادامه یافت (${error.message})`);
      }
    }
    const name = distinctVersions[0];
    const next = {
      versionCode,
      versionName: name,
      apkUrl: `https://github.com/ezzaeskardi-afk/plasco_managing/releases/download/v${name}/plasco-managing-${name}.apk`,
      sha256: apk.sha256,
      sizeBytes: apk.size,
      notes: [],
    };
    if (existing && typeof existing === 'object' && !Array.isArray(existing)) {
      if (typeof existing.notes === 'string' || (Array.isArray(existing.notes) && existing.notes.every((note) => typeof note === 'string'))) {
        next.notes = existing.notes;
      }
    }
    writeFileSync(manifestPath, `${JSON.stringify(next, null, 2)}\n`, 'utf8');
    manifest = next;
    info(`public/android-update.json بازنویسی شد (notes دست‌نخورده) — APK: ${relative(root, apkPath ?? '').split(sep).join('/')}`);
  }
} else if (!existsSync(manifestPath)) {
  row(false, 'public/android-update.json پیدا نشد');
} else {
  try {
    manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
  } catch (error) {
    row(false, `public/android-update.json: JSON خراب است (${error.message})`);
  }
}

if (manifest && (apk || versionCode != null || packageVersion != null)) {
  validateManifest(manifest);
}

if (manifest && apk) {
  row(manifest.sha256 === apk.sha256, manifest.sha256 === apk.sha256
    ? 'SHA-256 مانیفست با APK یکی است'
    : `SHA-256 مانیفست با APK یکی نیست (مانیفست ${manifest.sha256}، APK ${apk.sha256})`);
  if (manifest.sizeBytes === undefined) {
    info('sizeBytes در مانیفست نیست؛ حجم APK بررسی نشد');
  } else {
    row(manifest.sizeBytes === apk.size, manifest.sizeBytes === apk.size
      ? `حجم مانیفست با APK یکی است: ${fa(apk.size)} بایت`
      : `حجم مانیفست (${fa(manifest.sizeBytes)}) با APK (${fa(apk.size)}) یکی نیست`);
  }
}

// ------------------------------------------------------------------ نسخهٔ زنده (--live)

if (live) {
  try {
    const response = await fetch(liveUrl, {
      cache: 'no-store',
      headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
      signal: AbortSignal.timeout(15000),
    });
    if (!response.ok) {
      row(false, `مانیفست زنده جواب نداد: HTTP ${response.status}`);
    } else {
      const liveManifest = await response.json();
      const diffs = [];
      for (const field of ['versionCode', 'versionName', 'apkUrl', 'sha256', 'sizeBytes']) {
        if (liveManifest?.[field] !== manifest?.[field]) {
          diffs.push(`${field} (زنده ${liveManifest?.[field]} ≠ محلی ${manifest?.[field]})`);
        }
      }
      if (JSON.stringify(liveManifest?.notes ?? []) !== JSON.stringify(manifest?.notes ?? [])) diffs.push('notes');
      row(diffs.length === 0, diffs.length === 0
        ? 'مانیفست زنده با فایل محلی یکی است'
        : `مانیفست زنده با محلی فرق دارد: ${diffs.join('، ')}`);
    }
  } catch (error) {
    row(false, `گرفتن مانیفست زنده نشد: ${error.message}`);
  }
  if (typeof manifest?.apkUrl === 'string' && isTrustedApkUrl(manifest.apkUrl)) {
    try {
      const head = await fetch(manifest.apkUrl, {
        method: 'HEAD',
        redirect: 'follow',
        signal: AbortSignal.timeout(20000),
      });
      if (!head.ok) {
        row(false, `فایل APK روی GitHub جواب نداد: HTTP ${head.status}`);
      } else {
        const length = Number(head.headers.get('content-length'));
        if (!Number.isFinite(length) || length <= 0) {
          info('GitHub حجم APK را در HEAD نداد؛ فقط وجود فایل تأیید شد');
        } else {
          const sizeOk = manifest.sizeBytes === undefined || length === manifest.sizeBytes;
          row(sizeOk, sizeOk
            ? `فایل APK روی GitHub هست: ${fa(length)} بایت`
            : `حجم فایل روی GitHub (${fa(length)}) با مانیفست (${fa(manifest.sizeBytes)}) یکی نیست`);
        }
      }
    } catch (error) {
      row(false, `بررسی فایل APK روی GitHub نشد: ${error.message}`);
    }
  }
}

if (problems.length > 0) {
  console.error(`\n✗  مانیفست به‌روزرسانی درست نیست: ${fa(problems.length)} مورد.`);
  process.exit(1);
}
if (warnings.length > 0) console.log(`\n⚠  ${fa(warnings.length)} هشدار.`);
console.log('\n✓  مانیفست به‌روزرسانی با نسخه‌ها و APK جور است.');
