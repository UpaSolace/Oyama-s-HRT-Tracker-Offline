#!/usr/bin/env node
/**
 * Smoke-test the Android offline shell's web content in headless Chromium.
 *
 * It mirrors MainActivity: a local HTTPS-less origin serving dist/ with the
 * same CSP, an AndroidOffline JS bridge stub present before any script runs,
 * and the bridge script evaluated after load. It then checks that:
 *   - the app mounts and makes no /api or external requests;
 *   - the account, support and transparency entries are gone;
 *   - a complete-backup file chosen through <input type=file> is imported and
 *     survives a reload;
 *   - Blob downloads and window.open go through the Android bridge.
 *
 * Run: CHROME_BIN=/path/to/chrome-headless-shell node android/smoke-test.mjs
 */
import http from 'node:http';
import { createReadStream, existsSync, statSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from '@playwright/test';

const here = path.dirname(fileURLToPath(import.meta.url));
const dist = path.resolve(here, '..', 'dist');
const bridgeScript = await readFile(path.join(here, 'offline-bridge.js'), 'utf8');

const CSP =
    "default-src 'self'; script-src 'self'; worker-src 'self' blob:; " +
    "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; " +
    "font-src 'self' data:; object-src 'none'; base-uri 'self'; " +
    "frame-ancestors 'self'; form-action 'self';";

const MIME = {
    '.html': 'text/html; charset=utf-8',
    '.js': 'application/javascript; charset=utf-8',
    '.mjs': 'application/javascript; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.json': 'application/json; charset=utf-8',
    '.webmanifest': 'application/manifest+json',
    '.png': 'image/png',
    '.jpg': 'image/jpeg',
    '.jpeg': 'image/jpeg',
    '.svg': 'image/svg+xml',
    '.ico': 'image/x-icon',
    '.woff': 'font/woff',
    '.woff2': 'font/woff2',
    '.ttf': 'font/ttf',
    '.wasm': 'application/wasm',
    '.pdf': 'application/pdf',
    '.txt': 'text/plain; charset=utf-8',
};

function resolveFile(requestPath) {
    let p = decodeURIComponent(requestPath);
    if (p === '/') p = '/index.html';
    if (p.includes('..')) return null;
    const candidate = path.join(dist, p);
    if (candidate !== dist && !candidate.startsWith(dist + path.sep)) return null;
    if (existsSync(candidate) && statSync(candidate).isFile()) return candidate;
    if (!p.includes('.')) return path.join(dist, 'index.html');
    return null;
}

const server = http.createServer((req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1');
    if (url.pathname === '/api' || url.pathname.startsWith('/api/')) {
        res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
        res.end(JSON.stringify({ code: 'OFFLINE_APP', message: 'This offline build has no server.' }));
        return;
    }
    const file = resolveFile(url.pathname);
    if (!file) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Not Found');
        return;
    }
    const ext = path.extname(file).toLowerCase();
    const headers = {
        'Content-Type': MIME[ext] ?? 'application/octet-stream',
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
    };
    if (ext === '.html') {
        headers['Content-Security-Policy'] = CSP;
        headers['X-Frame-Options'] = 'SAMEORIGIN';
        headers['Referrer-Policy'] = 'no-referrer';
        headers['Cross-Origin-Opener-Policy'] = 'same-origin';
        headers['Permissions-Policy'] = 'camera=(), microphone=(), geolocation=()';
    }
    res.writeHead(200, headers);
    createReadStream(file).pipe(res);
});

await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const port = server.address().port;
const base = `http://127.0.0.1:${port}`;

const nowForSeed = Date.now();
const storage = {
    'app-onboarded': 'true',
    'hrt-lang': 'en',
    'app-auto-backup': 'false',
    'hrt-cal-method': 'ekf',
    'hrt-cal-history-mode': 'retrospective',
    'hrt-plan': JSON.stringify([
        {
            id: 'plan-smoke-1',
            route: 'injection',
            ester: 'EV',
            doseMG: 2,
            extras: {},
            everyDays: 1,
            timesPerDay: 1,
        },
    ]),
    'hrt-plan-at': String(nowForSeed),
};

let failed = 0;
const check = (ok, label, detail = '') => {
    if (ok) {
        console.log(`  ok   ${label}`);
    } else {
        failed++;
        console.error(`  FAIL ${label}${detail ? ` — ${detail}` : ''}`);
    }
};

const browser = await chromium.launch({
    executablePath: process.env.CHROME_BIN || undefined,
    headless: true,
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--disable-dev-shm-usage', '--disable-gpu'],
});
const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    deviceScaleFactor: 1,
    locale: 'en-US',
});
await context.addInitScript(
    seed => {
        const records = { saved: [], external: [], statusColors: [], reminders: null, cancelled: 0 };
        window.__offlineTest = records;
        window.AndroidOffline = {
            saveBase64(name, mime, base64) {
                records.saved.push({ name, mime, base64 });
            },
            setStatusBarColor(hex) {
                records.statusColors.push(hex);
            },
            openExternal(url) {
                records.external.push(String(url));
            },
            scheduleReminders(payload) {
                records.reminders = JSON.parse(payload);
            },
            cancelReminders() {
                records.cancelled++;
                records.reminders = null;
            },
            notificationPermission() {
                return 'granted';
            },
            requestNotificationPermission() {},
            platform() {
                return 'android-offline';
            },
        };
        if (!sessionStorage.getItem('offline-smoke-seed')) {
            for (const [key, value] of Object.entries(seed)) localStorage.setItem(key, value);
            sessionStorage.setItem('offline-smoke-seed', '1');
        }
    },
    storage,
);

const page = await context.newPage();
const requests = [];
const pageErrors = [];
const consoleErrors = [];
page.on('request', request => requests.push(request.url()));
page.on('pageerror', error => pageErrors.push(error.message));
page.on('console', message => {
    if (message.type() === 'error') consoleErrors.push(message.text());
});

const visibleButton = name =>
    page
        .getByRole('button', { name })
        .filter({ visible: true })
        .first();

const settingsButton = () => visibleButton('Settings');
const openCategory = async label => {
    await settingsButton().click();
    await visibleButton(new RegExp(`^${label}\\b`)).click();
};
const back = async () => {
    await page
        .getByRole('button', { name: /, Back$/ })
        .filter({ visible: true })
        .first()
        .click();
};

console.log('1. initial load and no network');
await page.goto(base, { waitUntil: 'load' });
await settingsButton().waitFor({ state: 'visible' });
await page.waitForTimeout(500);
check((await page.title()) === "Oyama's HRT Tracker Offline", 'app title');
check(
    await page.evaluate(() => typeof window.AndroidOffline?.saveBase64 === 'function'),
    'Android bridge is visible to the page before scripts run',
);
check(
    await page.evaluate(() => !document.body.innerText.includes('Account')),
    'no Account sign-in entry on the first screen',
);

console.log('2. empty-state cat and local reminders');
const emptyCatVisible = await page.evaluate(() => {
    const cats = [...document.querySelectorAll('svg[shape-rendering="crispEdges"]')].filter(svg =>
        (svg.getAttribute('viewBox') || '').includes(' 26 '),
    );
    return cats.some(svg => {
        const rect = svg.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
    });
});
check(emptyCatVisible, 'empty Home shows a pixel cat when cats are enabled');

await visibleButton('Medication plan').click();
const reminderSwitch = page.getByRole('switch', { name: 'Dose reminders' });
await reminderSwitch.waitFor({ state: 'visible' });
await reminderSwitch.click();
await page.waitForFunction(() => window.__offlineTest?.reminders?.events?.length > 0, null, {
    timeout: 10000,
});
const reminders = await page.evaluate(() => window.__offlineTest.reminders);
check(reminders.events.length > 0, 'enabling reminders schedules local Android notifications');
check(
    reminders.events.every(event => event.at > Date.now()),
    'scheduled reminder times are in the future',
);
check(reminders.events[0].title === 'Reminder', 'notification title stays generic (no medicine name)');
await page.getByRole('switch', { name: 'Dose reminders' }).click();
await page.waitForFunction(() => window.__offlineTest?.cancelled > 0, null, { timeout: 5000 });
check(await page.evaluate(() => window.__offlineTest.cancelled > 0), 'turning reminders off cancels the alarms');

console.log('3. server-only entries are gone');
await settingsButton().click();
await page.getByRole('button', { name: /^Data management\b/ }).filter({ visible: true }).first().waitFor();
check(
    !(await page.locator('body').innerText()).includes('Account'),
    'Settings has no Account row',
);

await visibleButton(/^General\b/).click();
await page.waitForTimeout(200);
check(
    !(await page.locator('body').innerText()).toLowerCase().includes('support this project'),
    'General settings has no funding/support row',
);
await back();
await visibleButton(/^About\b/).click();
await page.waitForTimeout(200);
check(
    !(await page.locator('body').innerText()).includes('Transparency'),
    'About has no server transparency entry',
);
check(
    (await page.locator('body').innerText()).includes('HRT guide'),
    'local HRT guide is still present',
);
await back();

console.log('4. file import still works');
await visibleButton(/^Data management\b/).click();
await visibleButton('Import data').click();
await page.getByText('Select JSON file').waitFor({ state: 'visible' });

const now = Date.now();
const empty = {
    events: [],
    labResults: [],
    doseTemplates: [],
    quickDoses: [],
    supplies: [],
    plan: [],
    deletions: { events: {}, labResults: {}, doseTemplates: {} },
};
const bundle = {
    format: 'oyama-hrt-complete-backup',
    formatVersion: 1,
    createdAt: new Date(now - 60_000).toISOString(),
    mode: 'transfem',
    modes: {
        transfem: {
            ...empty,
            events: [
                {
                    id: 'offline-smoke-1',
                    route: 'injection',
                    ester: 'EV',
                    doseMG: 2,
                    timeH: Math.floor(now / 3_600_000) - 24,
                    extras: {},
                    updatedAt: now - 60_000,
                },
            ],
        },
        transmasc: empty,
    },
    calibration: { method: 'ekf', historyMode: 'retrospective' },
    preferences: {},
};

await page.locator('input[type=file]').first().setInputFiles({
    name: 'offline-smoke-backup.json',
    mimeType: 'application/json',
    buffer: Buffer.from(JSON.stringify(bundle)),
});
const confirm = page.locator('[data-prompt="confirm"]');
await confirm.waitFor({ state: 'visible' });
await confirm.getByRole('button', { name: 'Merge', exact: true }).click();

for (let i = 0; i < 20; i++) {
    if (await page.locator('[data-prompt="alert"]').isVisible().catch(() => false)) break;
    const second = page.locator('[data-prompt="confirm"]');
    if (await second.isVisible().catch(() => false)) {
        const text = await second.innerText();
        if (/calibration/i.test(text)) {
            await second.getByRole('button', { name: /Use the backup/ }).click();
        }
    }
    await page.waitForTimeout(250);
}
const alert = page.locator('[data-prompt="alert"]');
await alert.waitFor({ state: 'visible' });
check((await alert.innerText()).includes('Backup merged.'), 'complete-backup import reports success');
await alert.getByRole('button', { name: 'OK', exact: true }).click();

const readIds = () =>
    page.evaluate(() => {
        const raw = localStorage.getItem('hrt-events');
        return raw ? JSON.parse(raw).map(event => event.id) : [];
    });
check((await readIds()).includes('offline-smoke-1'), 'imported record is in localStorage');

console.log('5. Android download and external-link bridge');
await page.evaluate(bridgeScript);
const bridgeResult = await page.evaluate(async () => {
    const blob = new Blob(['offline-smoke-download'], { type: 'text/plain' });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = 'offline-smoke.txt';
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
    URL.revokeObjectURL(url);

    // FileSaver/jsPDF dispatches a click on a detached anchor instead of
    // calling a.click(); the bridge must catch this too.
    const pdf = new Blob(['offline-smoke-pdf'], { type: 'application/pdf' });
    const pdfUrl = URL.createObjectURL(pdf);
    const pdfAnchor = document.createElement('a');
    pdfAnchor.href = pdfUrl;
    pdfAnchor.download = 'offline-smoke.pdf';
    pdfAnchor.dispatchEvent(new MouseEvent('click'));

    window.open('https://example.com/docs', '_blank', 'noopener');
    await new Promise(resolve => setTimeout(resolve, 400));
    return {
        saved: window.__offlineTest.saved,
        external: window.__offlineTest.external,
        statusColors: window.__offlineTest.statusColors,
    };
});
const saved = bridgeResult.saved[0];
const decoded = saved ? Buffer.from(saved.base64, 'base64').toString('utf8') : '';
check(
    !!saved && saved.name === 'offline-smoke.txt' && decoded === 'offline-smoke-download',
    'Blob download is handed to AndroidOffline.saveBase64',
    JSON.stringify(saved ? { name: saved.name, mime: saved.mime } : null),
);
const pdfSaved = bridgeResult.saved.find(file => file.name === 'offline-smoke.pdf');
const pdfDecoded = pdfSaved ? Buffer.from(pdfSaved.base64, 'base64').toString('utf8') : '';
check(
    !!pdfSaved && pdfSaved.mime === 'application/pdf' && pdfDecoded === 'offline-smoke-pdf',
    'FileSaver-style dispatchEvent download is handed to AndroidOffline.saveBase64',
);
check(
    bridgeResult.external.includes('https://example.com/docs'),
    'window.open is handed to AndroidOffline.openExternal',
);
check(bridgeResult.statusColors.length > 0, 'theme-colour meta syncs the Android system bars');

console.log('6. persistence across reload');
await page.reload({ waitUntil: 'load' });
await settingsButton().waitFor({ state: 'visible' });
check((await readIds()).includes('offline-smoke-1'), 'imported record survives a page reload');

console.log('7. no server/external traffic from the whole run');
const apiRequests = requests.filter(url => new URL(url).pathname === '/api' || new URL(url).pathname.startsWith('/api/'));
const externalRequests = requests.filter(url => {
    try {
        return new URL(url).origin !== base;
    } catch {
        return false;
    }
});
check(apiRequests.length === 0, '/api was never requested', apiRequests.join(', '));
check(externalRequests.length === 0, 'no external host was requested', externalRequests.join(', '));
check(pageErrors.length === 0, 'no uncaught page errors', pageErrors.join('; '));

if (consoleErrors.length) {
    console.log('  console errors seen (informational):');
    for (const error of [...new Set(consoleErrors)]) console.log(`    - ${error}`);
}

await context.close();
await browser.close();
server.close();

if (failed) {
    console.error(`\n${failed} check(s) failed`);
    process.exitCode = 1;
} else {
    console.log('\nAll offline smoke checks passed.');
}
