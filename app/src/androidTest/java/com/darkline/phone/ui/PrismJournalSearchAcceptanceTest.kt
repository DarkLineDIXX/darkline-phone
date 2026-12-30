// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class PrismJournalSearchAcceptanceTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val c get()=InstrumentationRegistry.getInstrumentation().targetContext

    private fun fixtureEvent(id:Long, kind:CallKind)=HistoryEvent(id,"+12025550100",null,"Synthetic caller",
        1_795_000_000_000L+id*1_000L,3L,kind,"fixture-line","US",false)
    private fun fixtureDay():HistoryDay=HistoryDay(LocalDate.now(),listOf(
        HistoryGroup("fixture-group",listOf(fixtureEvent(2,CallKind.Incoming),fixtureEvent(1,CallKind.Missed)))
    ))

    @Test fun noFalseCountersAndSeparateJournalActions() {
        assertTrue("Synthetic UI fixture must run on disposable emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        val loading=mutableStateOf(true)
        val filter=mutableStateOf<CallKind?>(null)
        var opens=0;var dials=0;var selected:String?=null
        val day=fixtureDay()
        ActivityScenario.launch(MainActivity::class.java).use{scenario->
            scenario.onActivity{activity->activity.setContent{
                DarkLinePhoneTheme{Surface(Modifier.fillMaxSize().systemBarsPadding()){
                    HistoryPane(groups=listOf(day),filter=filter.value,onFilter={filter.value=it},contacts=emptyMap(),region="US",
                        accounts=mapOf("fixture-line" to "Fixture SIM"),isDialer=true,canRead=true,
                        alertGate=NotificationGate.None,localLabels=emptyMap(),loading=loading.value,failed=false,
                        filtered=filter.value!=null,onDefault={},onRoleHelp={},onPermission={},onAlerts={},onAppSettings={},
                        onOpen={opens++},onDial={selected=it;dials++},onCopy={},onFillDialer={},onAddContact={},onRetry={},
                        missedCount=1,blockedCount=3)
                }}
            }}
            ui.onNodeWithTag("prism_history_missed").assertTextContains("—")
            ui.onNodeWithTag("prism_history_blocked").assertTextContains("—")
            ui.onNodeWithTag("prism_history_group").assertDoesNotExist()
            ui.runOnIdle{loading.value=false}
            ui.onNodeWithTag("prism_history_missed").assertTextContains("1")
            ui.onNodeWithTag("prism_history_blocked").assertTextContains("3")
            ui.onNodeWithTag("prism_history_list").performScrollToNode(hasTestTag("prism_history_group"))
            ui.onNodeWithTag("prism_history_group").performClick()
            ui.runOnIdle{assertEquals(1,opens);assertEquals(0,dials)}
            ui.onNodeWithContentDescription(c.getString(R.string.ui_call)).performClick()
            ui.runOnIdle{assertEquals(1,opens);assertEquals(1,dials);assertEquals("+12025550100",selected)}
            ui.onNodeWithTag("prism_history_expand").performClick()
            ui.onNodeWithTag("prism_history_list").performScrollToNode(hasText(exactTimeLabel(day.groups.first().entries.last().timestamp),substring=true))
            ui.onNodeWithText(exactTimeLabel(day.groups.first().entries.last().timestamp),substring=true).assertIsDisplayed()
            ui.onNodeWithTag("prism_history_list").performScrollToNode(hasTestTag("prism_history_blocked"))
            ui.onNodeWithTag("prism_history_blocked").performClick()
            ui.runOnIdle{assertEquals(CallKind.Blocked,filter.value)}
        }
    }

    @Test fun searchSeparatesDeniedLoadingFailureAndCounts() {
        assertTrue("Synthetic UI fixture must run on disposable emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        val allowed=mutableStateOf(false);val ready=mutableStateOf(false);val failed=mutableStateOf(false)
        var retries=0;var chosenEvent:HistoryGroup?=null;var dialedContact:ContactNumber?=null
        val privateFixture=ContactNumber(1,1,"fixture","Synthetic Contact","+12025550100",null,true)
        val day=fixtureDay()
        ActivityScenario.launch(MainActivity::class.java).use{scenario->
            scenario.onActivity{activity->activity.setContent{
                DarkLinePhoneTheme{Surface(Modifier.fillMaxSize().systemBarsPadding()){
                    PrismSearchResults(c,listOf(privateFixture),listOf(day),emptyMap(),{}, {chosenEvent=it},showPrompt=false,
                        contactsReady=ready.value,historyReady=ready.value,
                        canReadContacts=allowed.value,canReadHistory=allowed.value,
                        contactsFailed=failed.value,historyFailed=failed.value,
                        onRetry={retries++},query="Synthetic",onDialContact={dialedContact=it})
                }}
            }}
            ui.onNodeWithText("Synthetic Contact").assertDoesNotExist()
            ui.onNodeWithText("Synthetic caller").assertDoesNotExist()
            ui.onNodeWithTag("prism_search_contact_count").assertDoesNotExist()
            ui.onNodeWithTag("prism_search_call_count").assertDoesNotExist()
            ui.runOnIdle{allowed.value=true}
            ui.onNodeWithTag("prism_search_contact_count").assertDoesNotExist()
            ui.runOnIdle{ready.value=true}
            ui.onNodeWithTag("prism_search_contact_count").assertTextEquals("1")
            ui.onNodeWithContentDescription(c.getString(R.string.ui_call)).performClick()
            ui.runOnIdle{assertEquals(privateFixture,dialedContact)}
            ui.onNodeWithTag("prism_search_results").performScrollToNode(hasTestTag("prism_search_call_count"))
            ui.onNodeWithTag("prism_search_call_count").assertTextEquals("2")
            ui.onNodeWithTag("prism_search_results").performScrollToNode(hasTestTag("prism_search_facet_2"))
            ui.onNodeWithTag("prism_search_facet_2").performClick()
            ui.onNodeWithTag("prism_search_contact_count").assertDoesNotExist()
            // The visible count represents two actual journal events, not one
            // ambiguous aggregate. Both exact event IDs remain independently
            // reachable and open only their own recorded history.
            for(entry in day.groups.first().entries){
                val tag="prism_search_event_"+entry.id
                ui.onNodeWithTag("prism_search_results").performScrollToNode(hasTestTag(tag))
                ui.onNodeWithTag(tag).assertIsDisplayed().performClick()
                ui.runOnIdle{assertEquals(listOf(entry.id),chosenEvent?.entries?.map{it.id})}
            }
            ui.runOnIdle{failed.value=true}
            ui.onNodeWithText("Synthetic caller").assertDoesNotExist()
            ui.onNodeWithTag("prism_search_call_count").assertDoesNotExist()
            ui.onNodeWithText(c.getString(R.string.ui_retry)).performClick()
            ui.runOnIdle{assertEquals(1,retries);failed.value=false;allowed.value=false}
            ui.onNodeWithText("Synthetic Contact").assertDoesNotExist()
            ui.onNodeWithText("Synthetic caller").assertDoesNotExist()
        }
    }
}
