package com.jmeterwebinsightreport.core.parser;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** B5: which rows of a results file a Transaction Controller wrote as its parent sample's children. */
class TransactionRowsTest {

    /** The parent's label, or null; the row of a file without thread counts. */
    private static String parentOf(TransactionRows rows, String thread, String label, String message,
                                   long start, long elapsed, long idle) {
        TransactionRows.Nesting n = rows.parentOf(thread, label, message, start, elapsed, idle, -1, false);
        return n == null ? null : n.parent;
    }

    private static String tx(int n, int failing) {
        return "Number of samples in transaction : " + n + ", number of failing samples : " + failing;
    }

    @Test
    void aParentSampleIsWrittenFirstAndItsNextNRowsOnItsThreadAreItsChildren() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Checkout", tx(2, 0), 1000, 300, 50));
        assertEquals("Checkout", parentOf(rows, "TG 1-1", "Cart", "OK", 1000, 100, 0));
        assertEquals("Checkout", parentOf(rows, "TG 1-1", "Pay", "OK", 1150, 200, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1400, 10, 0), "the transaction had two children");
    }

    @Test
    void aControllerWithoutAParentSampleWritesItsRowAfterItsChildrenAndNestsNothing() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Cart", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Pay", "OK", 1100, 200, 0));
        assertNull(parentOf(rows, "TG 1-1", "Report Flow", tx(2, 0), 1000, 300, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1300, 10, 0),
                "the next row starts at the transaction's end, so it is not its child");
        assertNull(parentOf(rows, "TG 1-1", "Next", "OK", 1310, 10, 0));
    }

    @Test
    void aTransactionAroundOneRequestOfItsOwnNameIsNoneOfItsChildren() {
        // Without a parent sample: the request's row, then the transaction's, over the same time
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login"), false);
        for (long at = 1000; at < 3000; at += 1000) {
            assertNull(parentOf(rows, "TG 1-1", "Login", "OK", at, 100, 0));
            assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), at, 100, 0), "the request was not a transaction cut off");
        }
        // and with a redirect inside the request
        assertNull(parentOf(rows, "TG 1-1", "Login", "OK", 5000, 100, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Login-0", "Found", 5000, 50, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Login-1", "OK", 5050, 50, 0));
        assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), 5000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 5100, 10, 0));
    }

    @Test
    void transactionsAroundOneRequestAreNotNestedInEachOther() {
        // Without parent samples: Send, the inner transaction, the outer one, all over the same time
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Flow"), false);
        for (long at = 1000; at < 3000; at += 1000) {
            assertNull(parentOf(rows, "TG 1-1", "Send", "OK", at, 100, 0));
            assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), at, 100, 0));
            assertNull(parentOf(rows, "TG 1-1", "Flow", tx(1, 0), at, 100, 20));
        }
    }

    @Test
    void aParentSampleAroundOneParentSampleHoldsIt() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Flow"), false);
        assertNull(parentOf(rows, "TG 1-1", "Setup", "OK", 1000, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Flow", tx(1, 0), 1000, 100, 0));
        assertEquals("Flow", parentOf(rows, "TG 1-1", "Login", tx(2, 0), 1000, 100, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Send", "OK", 1000, 60, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Token", "OK", 1060, 40, 0));
        assertNull(parentOf(rows, "TG 1-1", "All", tx(1, 0), 1000, 100, 0), "a transaction without a parent sample around it");
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1100, 10, 0));
    }

    @Test
    void theFirstChildMayStartInTheTransactionsIdleTime() {
        // "Include timers" off: elapsed is the children's time, the pauses are idle time, and the
        // transaction really ends at start + elapsed + idle
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Checkout", tx(1, 0), 1000, 100, 500);
        assertEquals("Checkout", parentOf(rows, "TG 1-1", "Cart", "OK", 1400, 100, 0));
    }

    @Test
    void aNestedTransactionCountsAsOneChildAndBringsItsOwn() {
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Outer", tx(2, 0), 1000, 500, 0);
        assertEquals("Outer", parentOf(rows, "TG 1-1", "A", "OK", 1000, 100, 0));
        assertEquals("Outer", parentOf(rows, "TG 1-1", "Inner", tx(2, 0), 1100, 400, 0));
        assertEquals("Inner", parentOf(rows, "TG 1-1", "X", "OK", 1100, 200, 0));
        assertEquals("Inner", parentOf(rows, "TG 1-1", "Y", "OK", 1300, 200, 0));
        assertNull(parentOf(rows, "TG 1-1", "After", "OK", 1600, 10, 0));
    }

    /* A transaction cut off at the test end. JMeterThread ends it once more when the thread stops
       (doEndTransactionSampler) without setTransactionDone, so its row carries no "Number of samples"
       message, and its requests still follow it: a listener in the plan received the transaction alone,
       its requests inside it (E02: 20 such rows, 40 children; a listener counts 7,224, every row 7,264). */

    @Test
    void aTransactionCutOffAtTheEndNestsTheRowsAfterItInsideItsSpanWhenItsNameWasMarkedEarlier() {
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Search", tx(2, 0), 1000, 300, 0);
        parentOf(rows, "TG 1-1", "A", "OK", 1000, 150, 0);
        parentOf(rows, "TG 1-1", "B", "OK", 1150, 150, 0);
        assertNull(parentOf(rows, "TG 1-1", "Search", "", 1300, 300, 0), "the cut-off row is top-level");
        assertEquals("Search", parentOf(rows, "TG 1-1", "A", "OK", 1300, 150, 0));
        assertEquals("Search", parentOf(rows, "TG 1-1", "B", "OK", 1450, 140, 0));
    }

    @Test
    void aCutOffTransactionsChildrenEndWhereItsSpanEnds() {
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Search", tx(1, 0), 1000, 150, 0);
        parentOf(rows, "TG 1-1", "A", "OK", 1000, 150, 0);
        parentOf(rows, "TG 1-1", "Search", "", 1200, 150, 0);
        assertEquals("Search", parentOf(rows, "TG 1-1", "A", "OK", 1200, 150, 0));
        assertNull(parentOf(rows, "TG 1-1", "Late", "OK", 1350, 10, 0), "it starts at the span's end");
    }

    @Test
    void anUnmarkedRowOfANameNeverMarkedNestsNothing() {
        // -g cannot know such a row was a transaction: listed as a limit, not guessed
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Search", "", 1000, 300, 0));
        assertNull(parentOf(rows, "TG 1-1", "A", "OK", 1000, 150, 0));
    }

    @Test
    void aRequestNamedLikeItsTransactionIsNoCutOff() {
        // S1: a transaction "Login" holding a request "Login". The request has no message and the name
        // was marked, but nothing of its thread starts inside a request's span: the next row is the
        // request after it, or the next transaction
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Login", tx(2, 0), 1000, 200, 0);
        assertEquals("Login", parentOf(rows, "TG 1-1", "Login", "OK", 1000, 100, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Token", "OK", 1100, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Login", tx(2, 0), 1200, 200, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Login", "OK", 1200, 100, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Token", "OK", 1300, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1400, 10, 0));
    }

    @Test
    void otherThreadsRowsInBetweenAreNotChildren() {
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Checkout", tx(1, 0), 1000, 300, 0);
        assertNull(parentOf(rows, "TG 1-2", "Cart", "OK", 1000, 100, 0));
        assertEquals("Checkout", parentOf(rows, "TG 1-1", "Cart", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-2", "Pay", "OK", 1100, 100, 0));
    }

    @Test
    void withoutAThreadNothingIsNested() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "", "Checkout", tx(1, 0), 1000, 300, 0));
        assertNull(parentOf(rows, "", "Cart", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, null, "Cart", "OK", 1000, 100, 0));
    }

    @Test
    void theMarkersCountIsReadAndAnythingElseIsNoTransaction() {
        assertEquals(8, TransactionRows.childrenIn(tx(8, 1)));
        assertEquals(0, TransactionRows.childrenIn(tx(0, 0)), "an empty controller nests nothing");
        assertEquals(0, TransactionRows.childrenIn("OK"));
        assertEquals(0, TransactionRows.childrenIn(null));
        assertEquals(0, TransactionRows.childrenIn("Number of samples in transaction : x"));
    }

    @Test
    void aRequestsOwnSubResultsAreItsAndTakeNoPlaceAmongTheTransactionsChildren() {
        // JMeter writes Login's redirect hops right after it, named after it; N counts the direct children
        TransactionRows rows = new TransactionRows();
        rows.parentOf("TG 1-1", "Checkout", tx(2, 0), 1000, 300, 0, -1, false);
        TransactionRows.Nesting login = rows.parentOf("TG 1-1", "Login", "OK", 1000, 100, 0, -1, false);
        assertEquals("Checkout", login.parent);
        assertTrue(login.transaction);
        TransactionRows.Nesting hop = rows.parentOf("TG 1-1", "Login-0", "Found", 1000, 40, 0, -1, false);
        assertEquals("Login", hop.parent);
        assertFalse(hop.transaction, "a request's sub-result, not a transaction's child");
        assertEquals("Login-0", parentOf(rows, "TG 1-1", "Login-0-0", "OK", 1010, 10, 0), "a sub-result of a sub-result");
        assertEquals("Login", parentOf(rows, "TG 1-1", "Login-1", "OK", 1040, 60, 0));
        assertEquals("Checkout", parentOf(rows, "TG 1-1", "Home", "OK", 1100, 200, 0),
                "the transaction's second child, not left at the top level by the hops");
        assertNull(parentOf(rows, "TG 1-1", "After", "OK", 1400, 10, 0));
    }

    @Test
    void aRequestsOwnSubResultsAreItsOutsideATransactionToo() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Home Page", "OK", 1000, 100, 0));
        TransactionRows.Nesting hop = rows.parentOf("TG 1-1", "Home Page-0", "Found", 1000, 50, 0, -1, false);
        assertEquals("Home Page", hop.parent);
        assertFalse(hop.transaction);
        assertNull(parentOf(rows, "TG 1-2", "Home Page", "OK", 1010, 100, 0), "another thread's rows come in between");
        assertEquals("Home Page", parentOf(rows, "TG 1-1", "Home Page-1", "OK", 1050, 50, 0));
        assertEquals("Home Page", parentOf(rows, "TG 1-2", "Home Page-0", "OK", 1010, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Next", "OK", 1100, 10, 0));
        assertNull(parentOf(rows, "", "Home Page", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "", "Home Page-0", "OK", 1000, 50, 0), "without a thread nothing is nested");
    }

    @Test
    void aSubResultThatTookNoTimeMayStartAtItsRequestsEnd() {
        // seen in real results files: the last embedded resource, answered within the millisecond the page ended
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Page", "OK", 1000, 28, 0);
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-0", "OK", 1000, 28, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-1", "No Content", 1028, 0, 0));
    }

    @Test
    void aSamplerNamedLikeASubResultRanOnItsOwnWhenItsRequestHadEndedOrItsNumberIsNotTheNext() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Step", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Step-0", "OK", 1100, 100, 0), "it starts where Step ended");
        assertNull(parentOf(rows, "TG 1-1", "Step", "OK", 1300, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Step-1", "OK", 1300, 0, 0), "JMeter counts sub-results from 0");
    }

    @Test
    void aRenamedRequestsSubResultsAreKnownByRunningInsideIt() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Order 7", "OK", 1000, 100, 0));
        assertEquals("Order 7", parentOf(rows, "TG 1-1", "Order-0", "Found", 1000, 40, 0));
        assertEquals("Order 7", parentOf(rows, "TG 1-1", "Order-1", "OK", 1040, 60, 0));
        assertNull(parentOf(rows, "TG 1-1", "Order-0", "OK", 1100, 10, 0), "it starts where the request ended");
        assertNull(parentOf(rows, "TG 1-1", "Order", "OK", 1105, 10, 0), "a name with no number says nothing");
    }

    @Test
    void aTransactionNumberedByItsLoopIsNoSubResultOfItsOwnRequest() {
        // "Checkout-${__jm__Orders__idx}" around one request: its row comes after the request's and starts with it
        TransactionRows rows = new TransactionRows(java.util.Set.of("Checkout-0", "Checkout-1"), false);
        assertNull(parentOf(rows, "TG 1-1", "Pay", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout-0", tx(1, 0), 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout", "OK", 1200, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout-0", tx(1, 0), 1200, 100, 0), "around a request of the same name");
    }

    @Test
    void aSamplerThatTookNoTimeRightAfterTheRequestItIsNamedAfterRanOnItsOwn() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1000, 5, 0));
        assertNull(parentOf(rows, "TG 1-1", "Item-0", "OK", 1005, 0, 0), "a request's first sub-result starts with it");
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1010, 0, 0));
        assertEquals("Item", parentOf(rows, "TG 1-1", "Item-0", "OK", 1010, 0, 0), "a request that took no time either");
    }

    @Test
    void aThreadThatEndedLongAgoIsForgotten() {
        // An Open Model Thread Group starts a thread for every sample: millions in one file
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "User 0", "Page", "OK", 1000, 100, 0));
        for (int i = 1; i <= TransactionRows.ROWS_REMEMBERED; i++) {
            parentOf(rows, "User " + i, "Request", "OK", 1000 + i, 10, 0);
        }
        assertEquals("Page", parentOf(rows, "User 0", "Page-0", "OK", 1000, 50, 0), "a slow thread is still known");
        for (int i = 1; i <= 4 * TransactionRows.ROWS_REMEMBERED; i++) {
            parentOf(rows, "Later user " + i, "Request", "OK", 100_000 + i, 10, 0);
        }
        assertTrue(rows.threadsRemembered() <= 2 * TransactionRows.ROWS_REMEMBERED, "remembered: " + rows.threadsRemembered());
    }

    @Test
    void aResourceAfterARedirectedOneIsThePagesAndNotTheRedirects() {
        // a redirected resource's own hops are numbered from 0 under the page's name; the tolerance must not reach over
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Page", "OK", 1000, 12, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-0", "OK", 1000, 4, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-1", "OK", 1004, 5, 0));
        assertEquals("Page-1", parentOf(rows, "TG 1-1", "Page-0", "Found", 1004, 4, 0));
        assertEquals("Page-1", parentOf(rows, "TG 1-1", "Page-1", "OK", 1008, 1, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-2", "OK", 1009, 1, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-3", "OK", 1010, 2, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1012, 5, 0));
    }

    @Test
    void aSubResultMayLieAMillisecondOutsideItsRequest() {
        // JMeter reads its clock anew every 5 s, and a request's times and its sub-result's can come from two readings
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Page", "OK", 1000, 28, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-0", "OK", 1000, 28, 0));
        assertEquals("Page", parentOf(rows, "TG 1-1", "Page-1", "No Content", 1029, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Page-2", "OK", 1029, 5, 0), "a sampler of the plan that goes on counting");
        assertNull(parentOf(rows, "TG 1-1", "Old link", "OK", 2000, 28, 0));
        assertEquals("Old link", parentOf(rows, "TG 1-1", "Old link-0", "Found", 2000, 10, 0));
        assertEquals("Old link", parentOf(rows, "TG 1-1", "Old link-1", "OK", 1999, 28, 0));
    }

    /* A sub-result with sub-results of its own: JMeter fills the thread's name and the thread counts into a request and
       its own sub-results only. The group's first row names no thread, the rest the thread that did the work (F-248). */

    private static String counted(TransactionRows rows, String thread, String label, long start, long elapsed, int threads) {
        TransactionRows.Nesting n = rows.parentOf(thread, label, "OK", start, elapsed, 0, threads, false);
        return n == null ? null : n.parent + " of " + n.thread;
    }

    @Test
    void aGroupInsideASubResultIsItsThoughItsFirstRowNamesNoThread() {
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Page", 1000, 20, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", 1000, 10, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1010, 5, 2));
        assertNull(counted(rows, "", "Page-0", 1012, 2, 0), "it starts with no sub-result");
        assertNull(counted(rows, "", "Cart-0", 1010, 2, 0), "another request's name");
        assertNull(counted(rows, "", "Page-0", 1010, 9, 0), "it outlasts the sub-result");
        assertNull(counted(rows, "", "Page-0", 1010, 2, 2), "JMeter counts no threads into such a row");
        assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", 1010, 2, 0));
        assertEquals("Page-1 of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1012, 3, 0));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-2", 1015, 5, 2));
        assertNull(counted(rows, "TG 1-1", "Home", 1020, 5, 2));
        assertNull(counted(rows, "", "Page-0", 1015, 5, 0), "its thread has gone on");
    }

    @Test
    void aGroupDownloadedByAnotherThreadIsItsRequests() {
        TransactionRows rows = new TransactionRows();
        for (long at = 1000; at < 3000; at += 1000) {
            assertNull(counted(rows, "TG 1-1", "Page", at, 20, 2));
            assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", at, 10, 2));
            assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", at + 10, 10, 2));
            assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", at + 10, 2, 0));
            assertNull(counted(rows, "ResDownload-Thread-5", "Cart-1", at + 12, 3, 0), "another name");
            assertNull(counted(rows, "ResDownload-Thread-5", "Page-1", at + 12, 30, 0), "it outlasts the group");
            assertNull(counted(rows, "TG 1-2", "Page-1", at + 12, 3, 2), "a sampler of the plan on another thread");
            assertEquals("Page-1 of TG 1-1", counted(rows, "ResDownload-Thread-5", "Page-1", at + 12, 3, 0));
            assertEquals("Page-1 of TG 1-1", counted(rows, "ResDownload-Thread-5", "Page-2", at + 15, 5, 0));
            assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-2", at + 10, 3, 2));
            assertNull(counted(rows, "ResDownload-Thread-5", "Page-1", at + 12, 1, 0), "the request's thread has gone on");
        }
    }

    @Test
    void whenTwoThreadsGroupsBeginAtOnceBothAreRead() {
        TransactionRows rows = new TransactionRows();
        for (String thread : new String[] {"TG 1-1", "TG 1-2"}) {
            assertNull(counted(rows, thread, "Page", 1000, 20, 2));
            assertNotNull(counted(rows, thread, "Page-0", 1000, 10, 2));
            assertNotNull(counted(rows, thread, "Page-1", 1010, 10, 2));
        }
        assertNotNull(counted(rows, "", "Page-0", 1010, 2, 0));
        assertNotNull(counted(rows, "TG 1-1", "Page-1", 1012, 3, 0));
        assertNotNull(counted(rows, "", "Page-0", 1010, 3, 0));
        assertNotNull(counted(rows, "TG 1-2", "Page-1", 1013, 3, 0));
        assertNull(counted(rows, "TG 1-1", "Home", 1020, 5, 2));
        assertNull(counted(rows, "TG 1-2", "Page-1", 1020, 5, 2), "a sampler of the plan");
    }

    @Test
    void theThreadCountTellsAPagesNextPictureFromARedirectedOnesNextHop() {
        // Four pictures in one millisecond, the first of them redirected
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Page", 1000, 9, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", 1000, 5, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1005, 0, 2));
        assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", 1005, 0, 0));
        assertEquals("Page-1 of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1005, 0, 0));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-2", 1005, 0, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-3", 1005, 0, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-4", 1005, 4, 2));
        assertNull(counted(rows, "TG 1-1", "Home", 1009, 5, 2));
    }

    @Test
    void aSamplerThatGoesOnCountingAfterAScriptsSubResultsRanOnItsOwn() {
        // JMeter counts threads into what the sampler returned, not into what a script adds to it later
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Item", 1000, 9, 2));
        assertEquals("Item of TG 1-1", counted(rows, "TG 1-1", "Item-0", 1000, 2, 0));
        assertEquals("Item of TG 1-1", counted(rows, "TG 1-1", "Item-1", 1002, 7, 0));
        assertNull(counted(rows, "TG 1-1", "Item-2", 1009, 1, 2));
    }

    /* A transaction whose steps took 0 ms together: they start where the next sampler may start too. */

    @Test
    void aTransactionOfNoTimeHoldsItsStepsWhenNothingRanInItBefore() {
        TransactionRows rows = new TransactionRows(java.util.Set.of(), true);
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(2, 0), 1000, 0, 12), "the thread's first row");
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set variables", "OK", 1012, 0, 0));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set more", "OK", 1012, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1012, 30, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(1, 0), 1042, 0, 0), "after a request that took time");
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set variables", "OK", 1042, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Visit", tx(2, 0), 1042, 20, 0));
        assertEquals("Visit", parentOf(rows, "TG 1-1", "Prepare", tx(1, 0), 1042, 0, 0));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set variables", "OK", 1042, 0, 0), "inside another");
        assertEquals("Visit", parentOf(rows, "TG 1-1", "Home", "OK", 1042, 20, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1062, 20, 0));
    }

    @Test
    void aTransactionThatEndedAMillisecondEarlyByAnotherClockHoldsItsSteps() {
        TransactionRows rows = new TransactionRows(java.util.Set.of(), true);
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 900, 90, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(2, 0), 1000, 0, 46));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set variables", "OK", 1047, 0, 0));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set more", "OK", 1047, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1047, 90, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(1, 0), 1200, 0, 46));
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1248, 90, 0), "two milliseconds are no reading of the clock");
    }

    @Test
    void aRequestThatStartsWhereATransactionEndedIsNoStepOfIt() {
        TransactionRows rows = new TransactionRows(java.util.Set.of(), true);
        assertNull(parentOf(rows, "TG 1-1", "Set variables", "OK", 1012, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(1, 0), 1012, 0, 0), "without a parent sample");
        assertNull(parentOf(rows, "TG 1-1", "Home", "OK", 1012, 1, 0), "a step ends inside its transaction");
    }

    @Test
    void transactionsAroundOneThatTookNoTimeAreNotNestedInEachOther() {
        // Without parent samples: Send, Login around it, Step around both and Flow around that
        TransactionRows rows = new TransactionRows(java.util.Set.of(), true);
        for (long at = 1000; at < 3000; at += 1000) {
            assertNull(parentOf(rows, "TG 1-1", "Open", "OK", at, 40, 0));
            assertNull(parentOf(rows, "TG 1-1", "Send", "OK", at + 40, 0, 0));
            assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), at + 40, 0, 0));
            assertNull(parentOf(rows, "TG 1-1", "Step", tx(2, 0), at, 40, 0));
            assertNull(parentOf(rows, "TG 1-1", "Flow", tx(1, 0), at, 40, 0));
            assertNull(parentOf(rows, "TG 1-1", "Home", "OK", at + 40, 0, 0));
        }
    }

    @Test
    void whenTheTwoRowsDoNotSayTheStepStaysASample() {
        // Set variables, Prepare and Set more, all in one millisecond: either step may be Prepare's
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Prepare"), true);
        assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), 1000, 10, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Send", "OK", 1000, 10, 0));
        assertNull(parentOf(rows, "TG 1-1", "Set variables", "OK", 1020, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(1, 0), 1020, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Set more", "OK", 1020, 0, 0));
    }

    @Test
    void aFileNotKnownToHoldTheStepsHasNoneOfNoTime() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Buy"), false);
        assertNull(parentOf(rows, "TG 1-1", "Buy", tx(3, 0), 1000, 60, 0));
        assertNull(parentOf(rows, "TG 1-1", "Prepare data", "OK", 1060, 0, 0), "the plan's next sampler");
    }

    @Test
    void aTransactionOfNoTimeTakesNoRowOutsideItsOwnTime() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Prepare"), true);
        assertNull(parentOf(rows, "TG 1-1", "Prepare", tx(3, 0), 1000, 0, 0));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set variables", "OK", 1000, 0, 0));
        assertEquals("Prepare", parentOf(rows, "TG 1-1", "Set more", "OK", 1001, 0, 0), "by another clock");
        assertNull(parentOf(rows, "TG 1-1", "Ship", "OK", 1002, 0, 0), "it counted three, and this is none of them");
    }

    @Test
    void aTransactionOfNoTimeTakesNoMoreFailuresThanItCounted() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Prepare", "Check"), true);
        assertNull(rows.parentOf("TG 1-1", "Check", tx(2, 1), 1000, 0, 0, -1, true));
        assertNotNull(rows.parentOf("TG 1-1", "Verify", "Error", 1000, 0, 0, -1, true));
        assertNull(rows.parentOf("TG 1-1", "Ship", "Error", 1000, 0, 0, -1, true), "it counted one failing sample");
        assertNull(rows.parentOf("TG 1-1", "Prepare", tx(1, 0), 2000, 0, 0, -1, false));
        assertNull(rows.parentOf("TG 1-1", "Ship", "Error", 2000, 0, 0, -1, true), "it counted none");
    }

    /* What a first reading of a file shows. */

    /** The rows of a transaction of two requests, each given as start, elapsed; and of a request that follows it. */
    private static TransactionRows read(long[]... transactionThenRows) {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Buy"), false);
        for (long[] row : transactionThenRows) {
            parentOf(rows, "TG 1-1", row.length > 2 ? "Buy" : "Step", row.length > 2 ? tx((int) row[2], 0) : "OK", row[0], row[1], 0);
        }
        return rows;
    }

    @Test
    void theFileHoldsTheStepsWhenTransactionsThatTookTimeHaveThem() {
        assertFalse(new TransactionRows().showsChildren(), "a file without transactions says nothing");
        assertTrue(read(new long[] {1000, 60, 2}, new long[] {1000, 30}, new long[] {1030, 30}).showsChildren());
        assertFalse(read(new long[] {1000, 60, 2}, new long[] {1060, 30}).showsChildren(), "the next sampler");
        assertFalse(read(new long[] {1000, 60, 2}, new long[] {1059, 0}).showsChildren(), "the next one by another clock");
        assertFalse(read(new long[] {1000, 0, 2}, new long[] {1000, 0}).showsChildren(), "either");
        assertFalse(read(new long[] {900, 90}, new long[] {1000, 0, 2}, new long[] {1000, 30}).showsChildren(),
                "a request that outlasts it");
    }

    @Test
    void oneTransactionThatIsCertainlyEmptyIsEnoughToSayTheFileHoldsNoSteps() {
        long[][] withSteps = {{1000, 60, 1}, {1000, 60}, {2000, 60, 1}, {2000, 60}};
        assertTrue(read(withSteps).showsChildren());
        assertTrue(read(withSteps[0], withSteps[1], withSteps[2], withSteps[3], new long[] {3000, 60, 1},
                new long[] {3060, 0}).showsChildren(), "a timer may have taken its time, and its step none");
        assertFalse(read(withSteps[0], withSteps[1], withSteps[2], withSteps[3], new long[] {3000, 60, 1},
                new long[] {3060, 20}).showsChildren(), "nothing before it, and a request after it");
    }

    /* Two readings of the clock: a transaction without a parent sample that began a millisecond after its first step. */

    @Test
    void aTransactionThatBeganAMillisecondLateByAnotherClockHasHadItsSteps() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Flow"), true);
        assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), 1000, 18, 0));
        assertEquals("Login", parentOf(rows, "TG 1-1", "Send", "OK", 1000, 18, 0));
        assertNull(parentOf(rows, "TG 1-1", "Flow", tx(1, 0), 1001, 18, 0), "around Login");
        assertNull(parentOf(rows, "TG 1-1", "Pay", "OK", 1018, 9, 0), "it starts before Flow's end, and is none of its");
        assertNull(parentOf(rows, "TG 1-1", "Buy", tx(1, 0), 1026, 20, 0), "Pay ended a millisecond after it began");
        assertEquals("Buy", parentOf(rows, "TG 1-1", "Send", "OK", 1026, 20, 0), "and ran before it, not in it");
    }

    /* A file saved without the thread counts, -1 here. */

    @Test
    void withoutTheThreadCountsOnlyJMetersDownloadThreadsGoOnWithAGroup() {
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Page", 1000, 20, -1));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", 1000, 10, -1));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1010, 10, -1));
        assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", 1010, 2, -1));
        assertNull(counted(rows, "Steps 2-1", "Page-1", 1012, 3, -1), "a sampler of the plan on another thread");
        assertEquals("Page-1 of TG 1-1", counted(rows, "ResDownload-Thread-5", "Page-1", 1012, 3, -1));
    }
}
