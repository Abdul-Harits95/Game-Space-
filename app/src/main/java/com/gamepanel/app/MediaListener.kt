package com.gamepanel.app

import android.service.notification.NotificationListenerService

/**
 * Layanan kosong. Android hanya mengizinkan aplikasi membaca sesi media (judul lagu, sampul, tombol putar)
 * kalau aplikasi itu punya akses notifikasi, jadi layanan ini dibutuhkan oleh kartu Musik di panel.
 */
class MediaListener : NotificationListenerService()
