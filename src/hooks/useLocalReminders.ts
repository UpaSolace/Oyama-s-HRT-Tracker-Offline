import { useEffect, useSyncExternalStore } from 'react';
import type { DoseEvent } from '../../logic';
import type { PlanItem } from '../utils/plan';
import { startingClock } from '../utils/reminderTimes';
import {
    cancelLocalReminders,
    localReminderSupported,
    reminderState,
    scheduleLocalReminders,
    setReminderClocks,
    subscribeReminders,
    type ReminderState,
} from '../services/localReminders';
import { useTranslation } from '../contexts/LanguageContext';

const OFF: ReminderState = { on: false, clocks: {} };

export const useLocalReminderState = (): ReminderState =>
    useSyncExternalStore(subscribeReminders, reminderState, () => OFF);

/**
 * Keeps the Android alarm set in step with the plan and the log while the app
 * is open. The native side owns the alarms themselves, so this effect does not
 * need a server or a service worker.
 */
export function useLocalReminderSync({
    plan,
    events,
    ready,
}: {
    plan: PlanItem[];
    events: DoseEvent[];
    ready: boolean;
}): void {
    const { t } = useTranslation();
    const { on, clocks } = useLocalReminderState();

    // A drug new to the plan starts at the time of day it was last taken.
    useEffect(() => {
        if (!on) return;
        const fresh = plan.filter(item => clocks[item.id] === undefined);
        if (fresh.length === 0) return;
        const now = Date.now();
        setReminderClocks(Object.fromEntries(fresh.map(item => [item.id, startingClock(item, events, now)])));
    }, [on, plan, clocks, events]);

    useEffect(() => {
        if (!localReminderSupported()) return;
        if (!on) {
            cancelLocalReminders();
            return;
        }
        if (!ready) return;

        let current = true;
        const run = () => {
            if (!current) return;
            scheduleLocalReminders(plan, events, clocks, {
                title: t('reminder.push_title'),
                body: t('reminder.push_body'),
                end: t('reminder.push_end'),
                channelName: t('reminder.title'),
                channelDescription: t('reminder.desc'),
            });
        };
        // Wait for a burst of edits to settle before touching the alarms.
        const first = window.setTimeout(run, 1500);
        const interval = window.setInterval(run, 60 * 60_000);
        const onVisible = () => {
            if (!document.hidden) run();
        };
        document.addEventListener('visibilitychange', onVisible);
        window.addEventListener('focus', onVisible);
        return () => {
            current = false;
            window.clearTimeout(first);
            window.clearInterval(interval);
            document.removeEventListener('visibilitychange', onVisible);
            window.removeEventListener('focus', onVisible);
        };
        // The words depend on the language; a language change reschedules the
        // notifications so future ones are in the new language.
    }, [on, ready, plan, events, clocks, t]);
}
