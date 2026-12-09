package android.service.notification;
public abstract class NotificationListenerService extends android.app.Service {
    public void onNotificationPosted(StatusBarNotification sbn) { throw new RuntimeException("stub"); }
    public void onListenerConnected() { throw new RuntimeException("stub"); }
    public StatusBarNotification[] getActiveNotifications() { throw new RuntimeException("stub"); }
}
