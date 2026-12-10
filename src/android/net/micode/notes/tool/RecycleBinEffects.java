package net.micode.notes.tool;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;

import net.micode.notes.data.Notes;
import net.micode.notes.model.RecycleBin;
import net.micode.notes.ui.AlarmReceiver;
import net.micode.notes.widget.NoteWidgetProvider_2x;
import net.micode.notes.widget.NoteWidgetProvider_4x;

/** Refresh external state only after a recycle transaction has committed. */
public final class RecycleBinEffects {
    private RecycleBinEffects() { }

    public static boolean apply(Context context, RecycleBin.Result result, boolean restoring) {
        if (!result.success) {
            return false;
        }
        boolean success = true;
        for (RecycleBin.Item item : result.affected) {
            if (item.type != Notes.TYPE_NOTE) {
                continue;
            }
            try {
                Intent alarm = new Intent(context, AlarmReceiver.class);
                alarm.setData(ContentUris.withAppendedId(Notes.CONTENT_NOTE_URI, item.id));
                PendingIntent pending = PendingIntent.getBroadcast(context, 0, alarm, 0);
                AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
                manager.cancel(pending);
                if (restoring && item.alertDate > System.currentTimeMillis()) {
                    manager.set(AlarmManager.RTC_WAKEUP, item.alertDate, pending);
                } else {
                    pending.cancel();
                }
            } catch (RuntimeException error) {
                SafeLog.error("RecycleBinEffects", "Refresh reminder failed", error);
                success = false;
            }
            try {
                if (item.widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
                        && item.widgetType != Notes.TYPE_WIDGET_INVALIDE) {
                    Class<?> provider = item.widgetType == Notes.TYPE_WIDGET_2X
                            ? NoteWidgetProvider_2x.class : NoteWidgetProvider_4x.class;
                    Intent widget = new Intent(context, provider);
                    widget.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
                    widget.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] {item.widgetId});
                    context.sendBroadcast(widget);
                }
            } catch (RuntimeException error) {
                SafeLog.error("RecycleBinEffects", "Refresh widget failed", error);
                success = false;
            }
        }
        return success;
    }
}
