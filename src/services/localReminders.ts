import type { DoseEvent } from '../../logic';
import type { PlanItem } from '../utils/plan';
import { closingTime, reminderTimes, type ReminderClocks } from '../utils/reminderTimes';

// Offline dose reminders. The schedule is computed here from the plan and the
// log, then handed to the Android shell (android/), which owns the alarms and
// notifications. No server or push service is involved.

const STORAGE_KEY = 'app-reminders';
const DAY_MIN = 24 * 60;
const EMPTY: ReminderSettings = { on: false, clocks: {} };

interface ReminderSettings {
    on: boolean;
    clocks: ReminderClocks;
}

export interface ReminderState {
    on: boolean;
    clocks: ReminderClocks;
}

export interface ReminderWords {
    /** Notification title. Deliberately generic: no medicine name. */
    title: string;
    body: string;
    /** Used for the last reminder before the scheduling horizon. */
    end: string;
    channelName: string;
    channelDescription: string;
}

interface NativeReminderBridge {
    scheduleReminders?: (payload: string) => void;
    cancelReminders?: () => void;
    notificationPermission?: () => string;
    requestNotificationPermission?: () => void;
}

const bridge = (): NativeReminderBridge | null => {
    if (typeof window === 'undefined') return null;
    return (window as unknown as { AndroidOffline?: NativeReminderBridge }).AndroidOffline ?? null;
};

/** Only the Android shell provides the native alarm scheduler. */
export const localReminderSupported = (): boolean => typeof bridge()?.scheduleReminders === 'function';

const sameClocks = (a: ReminderClocks, b: ReminderClocks): boolean => {
    const ids = Object.keys(a);
    return ids.length === Object.keys(b).length && ids.every(id => a[id] === b[id]);
};

const load = (before: ReminderSettings): ReminderSettings => {
    try {
        if (typeof localStorage === 'undefined') return before;
        const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? 'null') as Partial<ReminderSettings> | null;
        if (!raw || typeof raw !== 'object') return EMPTY;
        const clocks: ReminderClocks = Object.fromEntries(
            Object.entries(raw.clocks ?? {}).filter(
                ([, value]) => Number.isInteger(value) && value >= 0 && value < DAY_MIN,
            ),
        );
        return {
            on: raw.on === true,
            clocks: sameClocks(clocks, before.clocks) ? before.clocks : clocks,
        };
    } catch {
        // Unreadable for a moment: keep what is known.
        return before;
    }
};

let settings = load(EMPTY);
let state: ReminderState = { on: settings.on, clocks: settings.clocks };
const listeners = new Set<() => void>();

const publish = () => {
    const next: ReminderState = { on: settings.on, clocks: settings.clocks };
    if (next.on === state.on && next.clocks === state.clocks) return;
    state = next;
    listeners.forEach(listener => listener());
};

const reload = () => {
    settings = load(settings);
    publish();
};

const save = (patch: Partial<ReminderSettings>) => {
    settings = { ...load(settings), ...patch };
    if (typeof localStorage !== 'undefined') localStorage.setItem(STORAGE_KEY, JSON.stringify(settings));
    publish();
};

if (typeof window !== 'undefined') {
    window.addEventListener('storage', event => {
        if (event.key === STORAGE_KEY || event.key === null) reload();
    });
}

export const subscribeReminders = (listener: () => void): (() => void) => {
    listeners.add(listener);
    return () => {
        listeners.delete(listener);
    };
};

export const reminderState = (): ReminderState => state;

export const setReminderClocks = (clocks: ReminderClocks): void => {
    reload();
    save({ clocks: { ...settings.clocks, ...clocks } });
};

/** Ask Android for notification permission; resolves once the system has answered. */
export async function requestNotificationPermission(): Promise<boolean> {
    const native = bridge();
    if (!native) return false;
    if (native.notificationPermission?.() === 'granted') return true;
    if (typeof native.requestNotificationPermission !== 'function') return false;

    return await new Promise<boolean>(resolve => {
        let settled = false;
        const finish = (granted: boolean) => {
            if (settled) return;
            settled = true;
            window.removeEventListener('android-notification-permission', onPermission);
            resolve(granted);
        };
        const onPermission = (event: Event) => {
            const detail = (event as CustomEvent<{ granted?: boolean }>).detail;
            finish(detail?.granted === true);
        };
        window.addEventListener('android-notification-permission', onPermission);
        native.requestNotificationPermission?.();
        // If the system prompt never answers, fall back to the current state.
        window.setTimeout(() => finish(native.notificationPermission?.() === 'granted'), 30_000);
    });
}

export async function turnRemindersOn(): Promise<'on' | 'blocked' | 'failed'> {
    if (!localReminderSupported()) return 'failed';
    try {
        if (!(await requestNotificationPermission())) return 'blocked';
        save({ on: true });
        return 'on';
    } catch {
        return 'failed';
    }
}

export function cancelLocalReminders(): void {
    bridge()?.cancelReminders?.();
    lastPayload = null;
}

export function turnRemindersOff(): void {
    save({ on: false });
    cancelLocalReminders();
}

let lastPayload: string | null = null;

/**
 * Recompute the next 60 days of reminders and replace the native alarm set.
 * The native side stores the list in SharedPreferences, so it can restore
 * alarms after a reboot without the app being open.
 */
export function scheduleLocalReminders(
    plan: PlanItem[],
    events: DoseEvent[],
    clocks: ReminderClocks,
    words: ReminderWords,
    nowMs: number = Date.now(),
): void {
    const native = bridge();
    if (typeof native?.scheduleReminders !== 'function') return;
    const times = reminderTimes(plan, events, clocks, nowMs);
    const closing = closingTime(times, nowMs);
    const payload = JSON.stringify({
        events: times.map(second => ({
            at: second * 1000,
            title: words.title,
            body: second === closing ? words.end : words.body,
        })),
        channelName: words.channelName,
        channelDescription: words.channelDescription,
    });
    if (payload === lastPayload) return;
    native.scheduleReminders(payload);
    lastPayload = payload;
}
