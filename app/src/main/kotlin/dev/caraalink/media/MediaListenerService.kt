package dev.caraalink.media

import android.service.notification.NotificationListenerService

/**
 * Only there so Android shows AA Bridge which music app plays what (PhoneMedia). It reads no
 * notifications. Declared in the "full" build only (src/debugTouch/AndroidManifest.xml): Play Protect
 * blocks sideloading apps that declare a notification listener in Indonesia.
 */
class MediaListenerService : NotificationListenerService()
