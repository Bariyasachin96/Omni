package com.sachinbaria.easyvoice

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

// Where Firebase Cloud Messaging hands an announcement (Announcements.kt). Declared
// in the manifest with the MESSAGING_EVENT action, above the library's own base
// service (priority -500), so the SDK's ServiceStarter resolves this one. Both
// callbacks come on the SDK's own background thread, never the main one.
//
// MissingFirebaseInstanceTokenRefresh is suppressed with the library's own reason:
// that lint rule asks for onNewToken, which firebase-messaging 26 deprecates ("Use
// onRegistered(String) instead"); with installation-id registration on, the SDK
// never calls onNewToken (FirebaseMessaging adds its token listener only when that
// registration is off) and reports every registration through onRegistered below.
@android.annotation.SuppressLint("MissingFirebaseInstanceTokenRefresh")
class AnnouncementService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        Announcements.show(this, message.data, message.messageId)
    }

    // Registration by the Firebase installation id (the manifest's
    // firebase_messaging_installation_id_enabled; Firebase's current way -- the old
    // registration tokens and onNewToken are deprecated in firebase-messaging 26).
    // Called after install, on the SDK's routine refresh, and when the id changes;
    // a new id carries no topics over (Firebase: "topic subscriptions aren't
    // carried over"), so Announcements joins the topic again then.
    override fun onRegistered(installationId: String) {
        Announcements.registered(this, installationId)
    }
}
