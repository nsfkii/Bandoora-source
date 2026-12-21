package com.example.bandoora

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecentSearchImeDeviceTest {
    @Test fun homeKeyboardSearchRecordsAndReturnsTheCommittedQuery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = RecentSearchPolicy.scopeKey(UserSession.getRole(context), UserSession.getUserId(context))
        val preferences = context.getSharedPreferences("bandoora_recent_searches", android.content.Context.MODE_PRIVATE)
        val key = "queries_$scope"
        val hadPreviousValue = preferences.contains(key)
        val previousValue = preferences.getString(key, null)
        val query = "Recent Ime Query Regression"

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                onView(withId(R.id.etSearch)).perform(click(), replaceText(query), pressImeActionButton())
                onView(withId(R.id.etSearchDestination)).check(matches(withText(query)))

                pressBack()
                onView(withId(R.id.etSearch)).perform(click(), replaceText(""))
                onView(withText(query)).check(matches(isDisplayed()))

                val saved = RecentSearchRepository.recent(context)
                assertEquals(query, saved.firstOrNull())
                assertEquals(1, saved.count { it.equals(query, ignoreCase = true) })
            }
        } finally {
            preferences.edit().apply {
                if (hadPreviousValue) putString(key, previousValue) else remove(key)
            }.commit()
        }
    }
}
