package com.hcmute.schedule;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class ScheduleWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId);
        }
    }

    public static void updateAllWidgets(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName provider = new ComponentName(context, ScheduleWidgetProvider.class);
        int[] ids = manager.getAppWidgetIds(provider);
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    private static int parseTimeToMinutes(String hhmm) {
        try {
            String[] parts = hhmm.trim().split(":");
            return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    private static void updateWidget(Context context, AppWidgetManager manager, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_schedule);

        Intent launchIntent = new Intent(context, MainActivity.class);
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent);

        Calendar now = Calendar.getInstance();
        String[] dayNames = new String[]{"CN", "Thứ 2", "Thứ 3", "Thứ 4", "Thứ 5", "Thứ 6", "Thứ 7"};
        String dayName = dayNames[now.get(Calendar.DAY_OF_WEEK) - 1];
        SimpleDateFormat dateFmt = new SimpleDateFormat("dd/MM/yyyy", Locale.getDefault());
        SimpleDateFormat shortDateFmt = new SimpleDateFormat("dd/MM", Locale.getDefault());
        String todayStr = dateFmt.format(new Date());
        int nowMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);

        views.setTextViewText(R.id.widget_date, dayName + ", " + shortDateFmt.format(new Date()));

        SharedPreferences prefs = context.getSharedPreferences(MainActivity.PREF_WIDGET, Context.MODE_PRIVATE);
        String rawJson = prefs.getString(MainActivity.KEY_WIDGET_TKB, "[]");

        List<JSONObject> todayItems = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(rawJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.getJSONObject(i);
                String date = item.optString("date", "").trim();
                String dayLabel = item.optString("dayLabel", "").trim();
                if (todayStr.equals(date) || (date.isEmpty() && dayLabel.startsWith(dayName))) {
                    todayItems.add(item);
                }
            }

            Collections.sort(todayItems, Comparator.comparingInt(o -> parseTimeToMinutes(o.optString("start", "23:59"))));

            if (arr.length() == 0) {
                views.setTextViewText(R.id.widget_status, "CHƯA CÓ DỮ LIỆU");
                views.setTextViewText(R.id.widget_subject, "Mở app để đăng nhập & đồng bộ TKB");
                views.setViewVisibility(R.id.widget_meta, View.GONE);
                views.setViewVisibility(R.id.widget_extra, View.GONE);
            } else if (todayItems.isEmpty()) {
                views.setTextViewText(R.id.widget_status, "LỊCH HÔM NAY");
                views.setTextViewText(R.id.widget_subject, "Hôm nay không có lịch học 🎉");
                views.setTextViewText(R.id.widget_meta, "Chạm để xem lịch cả tuần");
                views.setViewVisibility(R.id.widget_meta, View.VISIBLE);
                views.setViewVisibility(R.id.widget_extra, View.GONE);
            } else {
                JSONObject activeOrNext = null;
                boolean isOngoing = false;
                int remainingAfter = 0;

                for (int i = 0; i < todayItems.size(); i++) {
                    JSONObject item = todayItems.get(i);
                    int st = parseTimeToMinutes(item.optString("start", ""));
                    int en = parseTimeToMinutes(item.optString("end", ""));
                    if (en >= nowMinutes || en < 0) {
                        activeOrNext = item;
                        isOngoing = (st >= 0 && st <= nowMinutes && nowMinutes <= en);
                        remainingAfter = todayItems.size() - 1 - i;
                        break;
                    }
                }

                if (activeOrNext == null) {
                    JSONObject last = todayItems.get(todayItems.size() - 1);
                    views.setTextViewText(R.id.widget_status, "ĐÃ XONG HÔM NAY");
                    views.setTextViewText(R.id.widget_subject, last.optString("subject", ""));
                    views.setTextViewText(R.id.widget_meta, "Hoàn thành " + todayItems.size() + " buổi học hôm nay");
                    views.setViewVisibility(R.id.widget_meta, View.VISIBLE);
                    views.setViewVisibility(R.id.widget_extra, View.GONE);
                } else {
                    views.setTextViewText(R.id.widget_status, isOngoing ? "● ĐANG HỌC" : "MÔN TIẾP THEO");
                    views.setTextViewText(R.id.widget_subject, activeOrNext.optString("subject", ""));
                    String start = activeOrNext.optString("start", "");
                    String end = activeOrNext.optString("end", "");
                    String room = activeOrNext.optString("room", "");
                    String meta = start + " - " + end + (room.isEmpty() ? "" : " • Phòng: " + room);
                    views.setTextViewText(R.id.widget_meta, meta);
                    views.setViewVisibility(R.id.widget_meta, View.VISIBLE);

                    if (remainingAfter > 0) {
                        views.setTextViewText(R.id.widget_extra, "Sau đó còn " + remainingAfter + " buổi nữa hôm nay");
                        views.setViewVisibility(R.id.widget_extra, View.VISIBLE);
                    } else {
                        views.setTextViewText(R.id.widget_extra, "Buổi cuối cùng trong ngày");
                        views.setViewVisibility(R.id.widget_extra, View.VISIBLE);
                    }
                }
            }
        } catch (Exception e) {
            views.setTextViewText(R.id.widget_status, "UTE TKB");
            views.setTextViewText(R.id.widget_subject, "Chạm để mở ứng dụng");
            views.setViewVisibility(R.id.widget_meta, View.GONE);
            views.setViewVisibility(R.id.widget_extra, View.GONE);
        }

        manager.updateAppWidget(widgetId, views);
    }
}
