package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.Job

fun AppCompatActivity.refreshPublicDestinations(force: Boolean = false): Job =
    DestinationRepository.enqueueRefresh(applicationContext, force)
