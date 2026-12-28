package com.jmeterwebinsightreport.core.parser;

import org.junit.jupiter.api.Test;

import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_NOTHING;
import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_THE_NEXT;
import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_THE_REST;
import static org.junit.jupiter.api.Assertions.*;

/** B5: which rows of a results file a Transaction Controller wrote as its parent sample's children. */
class TransactionRowsTest {

    /** The parent's label, or null; the row of a file without thread counts. */
    private static String parentOf(TransactionRows rows, String thread, String label, String message,
                                   long start, long elapsed, long idle) {
        TransactionRows.Nesting n = rows.parentOf(thread, label, message, start, elapsed, idle, -1);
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
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login"));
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
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Flow"));
        for (long at = 1000; at < 3000; at += 1000) {
            assertNull(parentOf(rows, "TG 1-1", "Send", "OK", at, 100, 0));
            assertNull(parentOf(rows, "TG 1-1", "Login", tx(1, 0), at, 100, 0));
            assertNull(parentOf(rows, "TG 1-1", "Flow", tx(1, 0), at, 100, 20));
        }
    }

    @Test
    void aParentSampleAroundOneParentSampleHoldsIt() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Login", "Flow"));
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

    private static String stopped(TransactionRows rows, String label, String message, long start, long elapsed,
                                  TransactionKinds.Kind kind) {
        TransactionRows.Nesting n = rows.parentOf("TG 1-1", label, message, start, elapsed, 0, 1, kind);
        return n == null ? null : n.parent;
    }

    @Test
    void whatTheEndOfTheThreadCutOffHoldsEveryRowAfterIt() {
        TransactionRows rows = new TransactionRows();
        assertNull(stopped(rows, "Buy", "", 1000, 30, HOLDS_THE_REST));
        assertEquals("Buy", stopped(rows, "Look", tx(2, 0), 1000, 10, HOLDS_THE_NEXT));
        assertEquals("Look", stopped(rows, "Set", "OK", 1000, 10, HOLDS_NOTHING));
        assertEquals("Look", stopped(rows, "Check", "OK", 1010, 0, HOLDS_NOTHING));
        assertEquals("Buy", stopped(rows, "Cart", "OK", 1010, 20, HOLDS_NOTHING), "Look had its two");
        assertEquals("Buy", stopped(rows, "Pay", "", 1030, 0, HOLDS_THE_REST), "it was cut off in its first pause");
        assertEquals("Pay", stopped(rows, "Card", "OK", 1030, 0, HOLDS_NOTHING), "it took no time, at the very end");
        assertEquals("Pay", stopped(rows, "Card", "OK", 1032, 0, HOLDS_NOTHING), "two readings of the clock");
        assertNull(stopped(rows, "Home", "OK", 1040, 5, HOLDS_NOTHING), "another run's thread of the same name");
    }

    @Test
    void aTransactionInWhichNothingRanIsInsideTheOneThatWasCutOff() {
        TransactionRows rows = new TransactionRows();
        assertNull(stopped(rows, "Buy", "", 1000, 30, HOLDS_THE_REST));
        assertEquals("Buy", stopped(rows, "Extras", tx(0, 0), 1010, 0, HOLDS_NOTHING), "it is around nothing");
        assertEquals("Buy", stopped(rows, "Pay", "", 1010, 20, HOLDS_THE_REST));
        assertEquals("Pay", stopped(rows, "Card", "OK", 1010, 20, HOLDS_NOTHING));
        assertEquals("Pay", stopped(rows, "Extras", tx(0, 0), 1030, 0, HOLDS_NOTHING), "at the very end as well");
    }

    @Test
    void aTransactionAroundTheOneThatWasCutOffIsNoneOfItsSteps() {
        TransactionRows rows = new TransactionRows();
        assertNull(stopped(rows, "Buy", "", 1000, 30, HOLDS_THE_REST));
        assertEquals("Buy", stopped(rows, "Cart", "OK", 1000, 30, HOLDS_NOTHING));
        assertNull(stopped(rows, "Visit", tx(1, 0), 1000, 30, HOLDS_NOTHING), "it generates no parent sample");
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
        rows.parentOf("TG 1-1", "Checkout", tx(2, 0), 1000, 300, 0, -1);
        TransactionRows.Nesting login = rows.parentOf("TG 1-1", "Login", "OK", 1000, 100, 0, -1);
        assertEquals("Checkout", login.parent);
        assertTrue(login.transaction);
        TransactionRows.Nesting hop = rows.parentOf("TG 1-1", "Login-0", "Found", 1000, 40, 0, -1);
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
        TransactionRows.Nesting hop = rows.parentOf("TG 1-1", "Home Page-0", "Found", 1000, 50, 0, -1);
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
        TransactionRows rows = new TransactionRows(java.util.Set.of("Checkout-0", "Checkout-1"));
        assertNull(parentOf(rows, "TG 1-1", "Pay", "OK", 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout-0", tx(1, 0), 1000, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout", "OK", 1200, 100, 0));
        assertNull(parentOf(rows, "TG 1-1", "Checkout-0", tx(1, 0), 1200, 100, 0), "around a request of the same name");
    }

    @Test
    void aRowThatTookNoTimeAtTheEndOfTheRequestItIsNamedAfterIsAPartOfItUnlessTheFileShowsThePlansOwnSampler() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1000, 5, 0));
        assertEquals("Item", parentOf(rows, "TG 1-1", "Item-0", "OK", 1005, 0, 0), "as the Debug PostProcessor adds it");
        assertEquals("Item", parentOf(rows, "TG 1-1", "Item-1", "OK", 1005, 0, 0), "a second one");
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1010, 0, 0));
        assertEquals("Item", parentOf(rows, "TG 1-1", "Item-0", "OK", 1010, 0, 0), "in a request that took no time either");

        FirstSubResults firsts = new FirstSubResults();
        firsts.read(new TransactionKinds.Row(2, "TG 1-1", "Item", "OK", "200", true, 1, 900, 905, 5, 0, 0, 0),
                new TransactionKinds.Row(3, "TG 1-1", "Item-0", "OK", "200", true, 1, 909, 909, 0, 0, 0, 0));
        rows = new TransactionRows(java.util.Set.of(), true, firsts);
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1000, 5, 0));
        assertNull(parentOf(rows, "TG 1-1", "Item-0", "OK", 1005, 0, 0), "it once began after the request");
        assertNull(parentOf(rows, "TG 1-1", "Item", "OK", 1010, 0, 0));
        assertNull(parentOf(rows, "TG 1-1", "Item-0", "OK", 1010, 0, 0));
    }

    @Test
    void aPartMayCountOtherThreadsThanItsRequestWhileUsersStart() {
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Home", 1000, 50, 4));
        assertEquals("Home of TG 1-1", counted(rows, "TG 1-1", "Home-0", 1049, 1, 7));
        assertNull(counted(rows, "TG 1-1", "Home", 1100, 50, 8));
        assertEquals("Home of TG 1-1", counted(rows, "TG 1-1", "Home-0", 1150, 0, 9));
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
        TransactionRows.Nesting n = rows.parentOf(thread, label, "OK", start, elapsed, 0, threads);
        return n == null ? null : n.parent + " of " + n.thread;
    }

    @Test
    void aGroupInsideASubResultIsItsThoughItsFirstRowNamesNoThread() {
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "TG 1-1", "Page", 1000, 20, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", 1000, 10, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1010, 5, 2));
        assertNull(counted(rows, "", "Page-0", 1012, 2, -1), "it starts with no sub-result");
        assertNull(counted(rows, "", "Cart-0", 1010, 2, -1), "another request's name");
        assertNull(counted(rows, "", "Page-0", 1010, 9, -1), "it outlasts the sub-result");
        assertNull(counted(rows, "", "Page-0", 1010, 2, 2), "JMeter counts no threads into such a row");
        assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", 1010, 2, 0));
        assertEquals("Page-1 of TG 1-1", counted(rows, "TG 1-1", "Page-1", 1012, 3, 0));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-2", 1015, 5, 2));
        assertNull(counted(rows, "TG 1-1", "Home", 1020, 5, 2));
        assertNull(counted(rows, "", "Page-0", 1015, 5, -1), "its thread has gone on");
    }

    @Test
    void aRowWithoutAThreadThatCountsNoneIsNeverASample() {
        TransactionRows rows = new TransactionRows();
        assertNull(counted(rows, "", "Page-0", 1000, 5, 0), "no row before it names a thread: this is not how JMeter writes a file");
        assertNull(counted(rows, "TG 1-1", "Page", 1000, 20, 2));
        assertEquals("Page of TG 1-1", counted(rows, "", "Page-0", 1012, 2, 0), "it starts with no sub-result");
        assertEquals("Page of TG 1-1", counted(rows, "", "/logo.png", 1012, 2, 0), "a script's own part");
        assertNull(counted(rows, "", "Page-0", 1012, 2, 2), "it counts threads");
        assertNull(rows.parentOf("", "Flow", tx(1, 0), 1000, 20, 0, 0), "a transaction's row is never a part");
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

    /* A redirected picture's hops take no place among the N of the transaction around their page. */

    /** A page of 20 ms whose second picture is redirected twice: two rows of its hops name the page's thread. */
    private static void pageWithARedirectedPicture(TransactionRows rows, String in, long start) {
        assertEquals(in, counted(rows, "TG 1-1", "Page", start, 20, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-0", start, 10, 2));
        assertEquals("Page of TG 1-1", counted(rows, "TG 1-1", "Page-1", start + 10, 10, 2));
        assertEquals("Page-1 of TG 1-1", counted(rows, "", "Page-0", start + 10, 2, 0));
        assertEquals("Page-1 of TG 1-1", counted(rows, "TG 1-1", "Page-1", start + 12, 3, 0));
        assertEquals("Page-1 of TG 1-1", counted(rows, "TG 1-1", "Page-2", start + 15, 5, 0));
    }

    @Test
    void thePlacesOfAPicturesHopsGoToTheTransactionsNextSteps() {
        TransactionRows rows = new TransactionRows();
        assertNull(parentOf(rows, "TG 1-1", "Visit", tx(3, 0), 1000, 100, 0));
        assertEquals("Visit", parentOf(rows, "TG 1-1", "Buy", tx(2, 0), 1000, 50, 0));
        pageWithARedirectedPicture(rows, "Buy of TG 1-1", 1000);
        assertEquals("Buy of TG 1-1", counted(rows, "TG 1-1", "Pay", 1020, 30, 2));
        assertEquals("Visit of TG 1-1", counted(rows, "TG 1-1", "Home", 1050, 30, 2));
        assertEquals("Visit of TG 1-1", counted(rows, "TG 1-1", "Search", 1080, 20, 2));
        assertNull(counted(rows, "TG 1-1", "Bye", 1100, 5, 2));
    }

    @Test
    void thePlacesOfAPicturesHopsAreNotForTheSamplesAfterTheTransaction() {
        // Order around Prepare around a step of 0 ms and two pauses, without parent samples: Prepare is read as one
        TransactionRows rows = new TransactionRows();
        for (long at = 1000; at < 3000; at += 1000) {
            counted(rows, "TG 1-1", "Token", at, 0, 2);
            parentOf(rows, "TG 1-1", "Prepare", tx(4, 0), at, 0, 20);
            parentOf(rows, "TG 1-1", "Order", tx(1, 0), at, 0, 20);
            pageWithARedirectedPicture(rows, "Prepare of TG 1-1", at + 20);
            assertNull(counted(rows, "TG 1-1", "Pay", at + 40, 5, 2));
            assertNull(counted(rows, "TG 1-1", "Ship", at + 45, 5, 2));
        }
    }

    @Test
    void norAreTheyWhenAParentSampleLiesBetween() {
        // Order, with a parent sample, around Prepare around a step of 0 ms and pauses, which is read as one with it
        TransactionRows rows = new TransactionRows();
        parentOf(rows, "TG 1-1", "Prepare", tx(4, 0), 1000, 6, 45);
        parentOf(rows, "TG 1-1", "Order", tx(3, 0), 1000, 13, 58);
        assertEquals("Order of TG 1-1", counted(rows, "TG 1-1", "Token", 1013, 0, 2));
        pageWithARedirectedPicture(rows, "Order of TG 1-1", 1014);
        assertEquals("Order of TG 1-1", counted(rows, "TG 1-1", "Pay", 1051, 7, 2));
        counted(rows, "TG 1-1", "Cart", 1071, 25, 2);
        assertNull(counted(rows, "TG 1-1", "Bye", 1096, 5, 2));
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
