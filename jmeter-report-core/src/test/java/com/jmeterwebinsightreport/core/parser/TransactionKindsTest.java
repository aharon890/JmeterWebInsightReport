package com.jmeterwebinsightreport.core.parser;

import org.junit.jupiter.api.Test;

import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_NOTHING;
import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_THE_NEXT;
import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.HOLDS_THE_REST;
import static com.jmeterwebinsightreport.core.parser.TransactionKinds.Kind.NOT_KNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The first reading of a results file: which transactions' rows are followed by their steps' (F-844, F-277, F-845). */
class TransactionKindsTest {

    private TransactionKinds kinds = new TransactionKinds(true, true);
    private int line = 1;

    private int row(String thread, String label, long start, long elapsed, long bytes) {
        kinds.read(new TransactionKinds.Row(++line, thread, label, "OK", "200", true, 1, start, start + elapsed, elapsed, 0, 0, bytes));
        return line;
    }

    private int transaction(String label, int steps, long start, long elapsed, long idle, long bytes) {
        return transaction(label, steps, 0, "200", true, start, elapsed, idle, 0, bytes);
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private int transaction(String label, int steps, int failing, String code, boolean success, long start, long elapsed,
                            long idle, long latency, long bytes) {
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", label,
                "Number of samples in transaction : " + steps + ", number of failing samples : " + failing, code, success, 1,
                start, start + elapsed + idle, elapsed, idle, latency, bytes));
        return line;
    }

    @Test
    void theLatencyOfItsStepsIsWrittenOnlyInATransactionWithoutAParentSample() {
        int checkout = transaction("Checkout", 1, 0, "200", true, 1000, 5, 0, 3, 10);
        row("TG 1-1", "Home", 1002, 3, 10);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(checkout), "although the next row begins inside it");
    }

    @Test
    void theCodeOfAFailedStepIsWrittenOnlyInATransactionWithAParentSample() {
        // Everything took no time and ran in one millisecond: only the code tells
        row("TG 1-1", "Set", 1000, 0, 0);
        int parent = transaction("Checkout", 1, 1, "500", false, 1000, 0, 0, 0, 0);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Set", "made to fail", "500", false, 1, 1000, 1000, 0, 0, 0, 0));
        int none = transaction("Checkout", 1, 1, "", false, 1000, 0, 0, 0, 0);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Set", "made to fail", "500", false, 1, 1000, 1000, 0, 0, 0, 0));
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(parent));
        assertEquals(HOLDS_NOTHING, kinds.of(none));
    }

    @Test
    void aTransactionWithACodeIsNotAroundOneThatFailedWithoutOne() {
        // Saved without their steps. The code of a parent sample is that of its first failed step, and "Outer" has none
        int inner = transaction("Inner", 1, 1, "500", false, 1000, 20, 8, 0, 0);
        int outer = transaction("Outer", 1, 1, "", false, 1000, 20, 16, 0, 0);
        row("TG 1-1", "Home", 1040, 5, 7);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(inner));
        assertEquals(HOLDS_NOTHING, kinds.of(outer));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aFailedParentSampleHasNoCodeWhenItsFailedStepHasNone() {
        // A Java sampler that only says "failed". So a missing code by itself is no sign of a transaction without one
        int buy = transaction("Buy", 2, 1, "", false, 1000, 30, 0, 0, 0);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Java", "", "", false, 1, 1000, 1010, 10, 0, 0, 0));
        row("TG 1-1", "Next", 1010, 20, 0);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(buy));
        assertEquals(0, kinds.notKnown());
    }

    private int withoutAMessage(String label, String code, long start, long elapsed, long idle) {
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", label, "", code, true, 1, start, start + elapsed + idle, elapsed,
                idle, 0, 20));
        return line;
    }

    @Test
    void aTransactionThatWasCutOffIsNoStepOfTheOneInsideIt() {
        // The run ended in the pause after "Prepare", the first thing in "Visit": JMeter writes "Visit" with a code, no message
        withoutAMessage("Visit", "200", 1000, 20, 0);
        int prepare = transaction("Prepare", 2, 1000, 20, 0, 20);
        row("TG 1-1", "Cart", 1000, 9, 10);
        row("TG 1-1", "Pay", 1009, 11, 10);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(prepare));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void norDoesItLeaveTheOrderOfTheRowsInDoubt() {
        withoutAMessage("Visit", "200", 1000, 60, 20);
        row("TG 1-1", "Cart", 1000, 30, 5);
        int prepare = transaction("Prepare", 1, 1040, 20, 0, 10);
        row("TG 1-1", "Pay", 1041, 19, 10);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(prepare));
        assertEquals(0, kinds.notKnown());
    }

    private int stoppedInside(String label, String dataType, long start, long elapsed) {
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", label, "", "200", true, 1, start, start + Math.max(0, elapsed), elapsed,
                0, 0, 20).withDataType(dataType));
        return line;
    }

    /** "Buy" around "Pay" was finished once, both with a parent sample. */
    private void aWholeVisit() {
        transaction("Buy", 2, 1000, 30, 0, 20);
        row("TG 1-1", "Cart", 1000, 10, 10);
        transaction("Pay", 1, 1010, 20, 0, 10);
        row("TG 1-1", "Card", 1010, 20, 10);
    }

    @Test
    void whatTheEndOfAThreadCutOffHoldsTheRestOfItsRows() {
        aWholeVisit();
        int buy = stoppedInside("Buy", "", 1040, 30);
        row("TG 1-1", "Cart", 1040, 30, 10);
        int pay = stoppedInside("Pay", "", 1070, 0);
        row("TG 1-1", "Card", 1070, 0, 10);
        kinds.done();
        assertEquals(HOLDS_THE_REST, kinds.of(buy));
        assertEquals(HOLDS_THE_REST, kinds.of(pay));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void noneInWhichNothingRanTurnsItIntoARequest() {
        aWholeVisit();
        int buy = stoppedInside("Buy", "", 1040, 30);
        int extras = transaction("Extras", 0, 1050, 0, 0, 0);
        int pay = stoppedInside("Pay", "", 1050, 20);
        row("TG 1-1", "Card", 1050, 20, 10);
        kinds.done();
        assertEquals(HOLDS_THE_REST, kinds.of(buy));
        assertEquals(HOLDS_NOTHING, kinds.of(extras));
        assertEquals(HOLDS_THE_REST, kinds.of(pay));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void norDoesItNeedANameWhenJMeterGaveItNoEnd() {
        // No user ever finished it, but only a transaction can have the time 0 minus its start
        int pay = stoppedInside("Pay", "", 1_798_383_869_528L, -1_798_383_869_528L);
        row("TG 1-1", "Card", 1_798_383_869_528L, 0, 0);
        kinds.done();
        assertEquals(HOLDS_THE_REST, kinds.of(pay));
    }

    @Test
    void aRequestThatOnlyLooksLikeOneHoldsNothing() {
        // The last request but one of the user, with the name of a transaction and without a message
        aWholeVisit();
        int withAType = stoppedInside("Pay", "text", 1040, 10);
        row("TG 1-1", "Card", 1050, 0, 10);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(withAType), "a transaction has no type of data");

        kinds = new TransactionKinds(true, true);
        aWholeVisit();
        int notSaved = stoppedInside("Pay", null, 1040, 10);
        row("TG 1-1", "Card", 1050, 0, 10);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(notSaved), "the file does not say its type");

        kinds = new TransactionKinds(true, true);
        aWholeVisit();
        int another = stoppedInside("Card", "", 1040, 10);
        row("TG 1-1", "Home", 1050, 0, 10);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(another), "it is no transaction's name");

        kinds = new TransactionKinds(true, true);
        aWholeVisit();
        int before = stoppedInside("Pay", "", 1040, 10);
        row("TG 1-1", "Card", 1050, 5, 10);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(before), "its thread went on after its end");
    }

    @Test
    void aTransactionWithoutAParentSampleIsAroundTheOneThatWasCutOffInIt() {
        aWholeVisit();
        int buy = stoppedInside("Buy", "", 1040, 30);
        row("TG 1-1", "Cart", 1040, 10, 10);
        int pay = transaction("Pay", 1, 1050, 20, 0, 10);
        row("TG 1-1", "Card", 1050, 20, 10);
        int visit = transaction("Visit", 1, 1040, 30, 0, 20);
        kinds.done();
        assertEquals(HOLDS_THE_REST, kinds.of(buy));
        assertEquals(HOLDS_THE_NEXT, kinds.of(pay));
        assertEquals(HOLDS_NOTHING, kinds.of(visit), "its row was written when it ended, after its steps");
    }

    @Test
    void aPartAtTheEndOfAStepIsNoStep() {
        // All in two milliseconds: only the numbers tell, and the step has those of its part
        int buy = transaction("Buy", 2, 1000, 1, 0, 30);
        row("TG 1-1", "Order", 1000, 1, 20);
        row("TG 1-1", "Order-0", 1001, 0, 15);
        row("TG 1-1", "Pay", 1001, 0, 10);
        row("TG 1-1", "Home", 1050, 5, 7);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(buy));
        assertEquals(1, kinds.notKnown(), "the request, of which nothing else shows whether \"Order-0\" is a part");
    }

    /** Three transactions, each the first thing in the one around it, of 20 ms and then a pause in the outer one. */
    private int[] visit(long start) {
        transaction("Visit", 2, start, 30, 100, 40);
        int order = transaction("Order", 1, start, 20, 0, 20);
        int prepare = transaction("Prepare", 1, start, 20, 0, 20);
        row("TG 1-1", "Check", start, 20, 20);
        row("TG 1-1", "Pay", start + 120, 10, 20);
        return new int[] {order, prepare};
    }

    private int[] visitThatWasCutOff(String code, long start) {
        withoutAMessage("Visit", code, start, 20, 0);
        int order = transaction("Order", 1, start, 20, 0, 20);
        int prepare = transaction("Prepare", 1, start, 20, 0, 20);
        row("TG 1-1", "Check", start, 20, 20);
        return new int[] {order, prepare};
    }

    @Test
    void aTransactionThatWasCutOffSaysWhatTheOneInsideItIsAndNothingOfTheOthers() {
        // No row of the whole visits shows by itself whether "Order" holds "Prepare", or the other way round (C-0808)
        int[] whole = visit(1000);
        int[] cutOff = visitThatWasCutOff("200", 2000);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(cutOff[0]));
        assertEquals(HOLDS_THE_NEXT, kinds.of(cutOff[1]));
        assertEquals(NOT_KNOWN, kinds.of(whole[0]));
    }

    @Test
    void aTransactionThatWasCutOffHasNoCodeWhenItsLastStepHadNone() {
        // A Java Request that was given no code, or a transaction in which nothing had run yet
        visit(1000);
        int[] cutOff = visitThatWasCutOff("", 2000);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(cutOff[0]));
        assertEquals(HOLDS_THE_NEXT, kinds.of(cutOff[1]));
    }

    @Test
    void aRequestWithNeitherACodeNorAMessageRanInTheTransaction() {
        // A Java Request as JMeter gives it. No transaction of the file has its name
        withoutAMessage("Pay", "", 1000, 20, 0);
        int buy = transaction("Buy", 1, 1000, 20, 0, 20);
        row("TG 1-1", "Home", 1020, 20, 20);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(buy));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aStepTwoMillisecondsOutsideItsTransactionIsNoProof() {
        // JMeter's clock was read twice in the run's first second: "Check" ended at 1048, and "Order" at 1046
        int order = transaction("Order", 1, 1000, 6, 40, 20);
        transaction("Prepare", 1, 1000, 6, 40, 20);
        row("TG 1-1", "Check", 1042, 6, 20);
        int next = transaction("Order", 1, 2000, 6, 0, 20);
        transaction("Prepare", 1, 2000, 6, 0, 20);
        row("TG 1-1", "Check", 2000, 6, 20);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(order));
        assertEquals(NOT_KNOWN, kinds.of(next), "the first one is no proof for the others");
    }

    @Test
    void aTransactionThatWasCutOffIsNoRequestWhenAnotherRunFollowsInTheFile() {
        visit(1000);
        int[] cutOff = visitThatWasCutOff("200", 2000);
        visit(90_000);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(cutOff[0]), "only what ran in it would make it one without a parent sample");
    }

    @Test
    void aRequestWithTheNameOfATransactionIsNoneWhenItsThreadGoesOn() {
        // All in one millisecond: a "Visit" that is a Java Request, in a "Login" without a parent sample, and then "Home"
        visit(1000);
        withoutAMessage("Visit", "", 2000, 0, 0);
        int login = transaction("Login", 1, 2000, 0, 0, 20);
        withoutAMessage("Home", "", 2000, 0, 0);
        row("TG 1-1", "Next", 2100, 5, 7);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(login));
    }

    @Test
    void aRequestWithACodeAndNoMessageRanInTheTransactionWhenItsThreadGoesOnAfterIt() {
        // A Java Request says no message. No row of a thread begins after a transaction that the end of the run cut off
        withoutAMessage("Login", "200", 1000, 20, 0);
        int login = transaction("Login", 1, 1000, 20, 0, 20);
        withoutAMessage("Home", "200", 1021, 0, 0);
        withoutAMessage("Cart", "200", 1100, 9, 0);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(login));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aRequestWithACodeAndNoMessageIsReadAsAStepAndCountedWhereItMayBeATransaction() {
        // Two plans that JMeter writes the same rows for: a "Login" without a parent sample around a Java Request "Visit", and
        // then "Home", which begins in the millisecond in which they end; or a "Visit" that was cut off, around a "Login"
        // with a parent sample, its timers included, that waited before its only step "Home"
        withoutAMessage("Visit", "200", 1000, 20, 0);
        int login = transaction("Login", 1, 1000, 20, 0, 20);
        withoutAMessage("Home", "200", 1020, 0, 0);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(login));
        assertEquals(1, kinds.notKnown());
    }

    @Test
    void aTransactionWhoseStepsAreNotInTheFileHoldsNothing() {
        // The next request begins a millisecond before the transaction's end, by JMeter's clock (F-277)
        int checkout = transaction("Checkout", 2, 1000, 72, 0, 882);
        row("TG 1-1", "Browse", 1071, 27, 189);
        row("TG 1-1", "Item", 1098, 31, 444);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(checkout));
    }

    @Test
    void theNearestRowOfTheSamePlaceDecidesWhatOneRowCannot() {
        // Steps of 0 ms after a transaction that is over in the same millisecond, and once with a pause that tells
        int[] same = new int[3];
        for (int i = 0; i < 3; i++) {
            row("TG 1-1", "Set", 1000 + i, 0, 0);
            same[i] = transaction("Checkout", 1, 1000 + i, 0, 0, 0);
        }
        row("TG 1-1", "Set", 2000, 5, 0);
        int told = transaction("Checkout", 1, 2000, 5, 0, 0);
        row("TG 1-1", "Set", 3000, 0, 0);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(told));
        for (int i : same) {
            assertEquals(HOLDS_NOTHING, kinds.of(i));
        }
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aTransactionAroundOneOfTheSameTimeIsNotKnownUnlessAStepHadALatency() {
        // Parent samples inside each other, or the first one without a parent sample inside the second: the same rows
        int outer = transaction("Outer", 1, 1000, 20, 0, 50);
        int inner = transaction("Inner", 1, 1000, 20, 0, 50);
        row("TG 1-1", "Script", 1000, 20, 50);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(outer));
        assertEquals(HOLDS_THE_NEXT, kinds.of(inner));
        assertEquals(1, kinds.notKnown());

        // Without a parent sample it would have the latency of the request
        kinds = new TransactionKinds(true, true);
        outer = transaction("Outer", 1, 1000, 20, 0, 50);
        transaction("Inner", 1, 1000, 20, 0, 50);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Request", "OK", "200", true, 1, 1000, 1020, 20, 0, 9, 50));
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(outer));
    }

    @Test
    void withoutIdleTimesTheStepsHaveToAddUp() {
        kinds = new TransactionKinds(false, true);
        // A timer before the first step: it begins after start + elapsed, which is all the file says of the end
        row("TG 1-1", "Home", 900, 10, 7);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Buy", "Number of samples in transaction : 2, number of failing samples : 0",
                "200", true, 1, 1000, 1011, 11, 0, 0, 30));
        int parent = line;
        row("TG 1-1", "Login", 1100, 5, 10);
        row("TG 1-1", "Pay", 1200, 6, 20);
        row("TG 1-1", "Home", 1300, 10, 7);
        kinds.read(new TransactionKinds.Row(++line, "TG 1-1", "Browse", "Number of samples in transaction : 1, number of failing samples : 0",
                "200", true, 1, 1290, 1300, 10, 0, 0, 7));
        int none = line;
        row("TG 1-1", "Home", 1400, 10, 7);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(parent));
        assertEquals(HOLDS_NOTHING, kinds.of(none), "the next row adds up too, but the last one ran inside it");
    }

    @Test
    void withoutIdleTimesTheTimeLeftOverCanBeAPause() {
        kinds = new TransactionKinds(false, true);
        int visit = transaction("Visit", 1, 1000, 30, 0, 9);
        int prepare = transaction("Prepare", 2, 1000, 28, 0, 9);
        row("TG 1-1", "Check", 1000, 16, 4);
        row("TG 1-1", "Reserve", 1016, 12, 5);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(visit), "its 2 ms more can be a pause at its end: read by the times, and counted");
        assertEquals(HOLDS_THE_NEXT, kinds.of(prepare));

        // Steps with other bytes are not its steps, whatever the times are
        kinds = new TransactionKinds(false, true);
        visit = transaction("Visit", 1, 1000, 30, 0, 8);
        transaction("Prepare", 2, 1000, 28, 0, 9);
        row("TG 1-1", "Check", 1000, 16, 4);
        row("TG 1-1", "Reserve", 1016, 12, 5);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(visit));
    }

    @Test
    void withoutIdleTimesOnlyThoseBeforeTheSameTransactionTell() {
        // "Visit" without a parent sample around "Visit" with one, around "Buy"
        kinds = new TransactionKinds(false, true);
        int inner = transaction("Visit", 1, 1000, 20, 0, 9);
        transaction("Buy", 1, 1000, 20, 0, 9);
        row("TG 1-1", "Cart", 1000, 20, 9);
        int outer = transaction("Visit", 1, 1000, 20, 0, 9);
        row("TG 1-1", "Home", 1030, 5, 7);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(outer));
        assertEquals(NOT_KNOWN, kinds.of(inner));

        // One before the same transaction does: the second "Token" began before "Login", so "Login" was not around it
        kinds = new TransactionKinds(false, true);
        int first = transaction("Login", 1, 1000, 2, 0, 9);
        transaction("Token", 1, 1000, 2, 0, 9);
        row("TG 1-1", "Set", 1000, 2, 9);
        row("TG 1-1", "Home", 1030, 5, 7);
        transaction("Login", 1, 1101, 0, 0, 9);
        transaction("Token", 1, 1100, 0, 0, 9);
        row("TG 1-1", "Set", 1101, 0, 9);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(first));
    }

    @Test
    void theOrderOfTheRowsProvesNothingWhereTwoThreadsWroteUnderOneName() {
        row("TG 1-1", "Home", 1000, 100, 7);
        row("TG 1-1", "Home", 1050, 100, 7);
        int checkout = transaction("Checkout", 1, 1200, 50, 0, 9);
        row("TG 1-1", "Pay", 1210, 40, 9);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(checkout));
    }

    @Test
    void aRequestThatOutlastsTheTransactionIsItsStepOnlyWhenTheNumbersAddUp() {
        // Two engines wrote under the same thread names: the other one's request began in the transaction's time
        row("TG 1-1", "Home", 900, 10, 7);
        int checkout = transaction("Checkout", 1, 1029, 23, 0, 9);
        row("TG 1-1", "Search", 1030, 69, 9);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(checkout));

        // The computer's clock was set by 8 ms after the transaction began
        kinds = new TransactionKinds(true, true);
        row("TG 1-1", "Home", 900, 10, 7);
        checkout = transaction("Checkout", 2, 1000, 30, 0, 9);
        row("TG 1-1", "Cart", 1008, 28, 4);
        row("TG 1-1", "Pay", 1036, 2, 5);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(checkout));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aRequestOfAnotherThreadSaysNothingOfTheOtherTransactions() {
        row("TG 1-1", "Home", 1000, 10, 7);
        int parent = transaction("Checkout", 1, 1100, 0, 0, 0);
        row("TG 1-1", "Pay", 1100, 0, 0);
        // The same place in the plan, and next to it the other engine's request
        row("TG 1-1", "Home", 1200, 10, 7);
        int beside = transaction("Checkout", 1, 1300, 23, 0, 9);
        row("TG 1-1", "Pay", 1301, 69, 9);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(beside));
        assertEquals(HOLDS_THE_NEXT, kinds.of(parent));
    }

    @Test
    void aTransactionWithTheCodeOfAFailedStepIsNotSaidToHoldNothing() {
        row("TG 1-1", "Home", 900, 10, 7);
        int checkout = transaction("Checkout", 1, 1, "500", false, 1029, 23, 0, 0, 9);
        row("TG 1-1", "Search", 1030, 69, 9);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(checkout), "read as before, and counted for the note");
        assertEquals(1, kinds.notKnown());
    }

    @Test
    void stepsThatAddUpAreKnownAlthoughTheClockWasSetBack() {
        row("TG 1-1", "Home", 1000, 100, 7);
        int checkout = transaction("Checkout", 2, 1095, 30, 0, 9);
        row("TG 1-1", "Cart", 1095, 10, 4);
        row("TG 1-1", "Pay", 1105, 20, 5);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(checkout));
        assertEquals(0, kinds.notKnown());
    }

    @Test
    void aFileOfOneThreadIsKnownToBeSortedByATransactionAmidItsSteps() {
        row("TG 1-1", "Cart", 1000, 10, 4);
        int amid = transaction("Checkout", 2, 1000, 20, 0, 9);
        row("TG 1-1", "Pay", 1010, 10, 5);
        // Its first step began a millisecond after it, so it stands before both, as with a parent sample
        int first = transaction("Checkout", 2, 1030, 20, 1, 9);
        row("TG 1-1", "Cart", 1031, 10, 4);
        row("TG 1-1", "Pay", 1041, 10, 5);
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(amid));
        assertEquals(NOT_KNOWN, kinds.of(first));
    }

    /** Sorted by its time stamps, a file has every transaction before its steps, one without a parent sample too. */
    @Test
    void theOrderOfTheRowsProvesNothingInAFileThatWasSortedByItsTimeStamps() {
        assertEquals(NOT_KNOWN, kinds.of(checkoutBesideALongRequest(0)));
        assertEquals(1, kinds.notKnown());

        // JMeter writes a row when its sample ends: one that ended later and began earlier stands further down
        kinds = new TransactionKinds(true, true);
        assertEquals(HOLDS_THE_NEXT, kinds.of(checkoutBesideALongRequest(700)));
        assertEquals(0, kinds.notKnown());
    }

    /** Saved with neither: a request of a few milliseconds after a transaction can be taken for its only step by chance. */
    @Test
    void withoutIdleTimeAndSubResultsTheNextRowIsNoStepByChance() {
        kinds = new TransactionKinds(false, true);
        row("TG 1-1", "Home", 900, 10, 7);
        int first = transaction("Visit", 1, 1000, 2, 0, 0);
        row("TG 1-1", "Order", 1770, 2, 0);
        transaction("Visit", 1, 1900, 3, 0, 0);
        row("TG 1-1", "Order", 1905, 1, 0);
        transaction("Visit", 1, 2000, 1, 0, 0);
        row("TG 1-1", "Order", 2005, 4, 0);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(first), "read by the next row's time, and counted for the note");
        assertEquals(1, kinds.notKnown());
    }

    /** The same where every page has the same size: once in a while the time and the bytes add up by chance too. */
    @Test
    void withoutIdleTimeAndSubResultsOneThatAddsUpAmongOthersIsNoProof() {
        kinds = new TransactionKinds(false, true);
        for (long elapsed : new long[] {2, 3, 1}) {
            row("TG 1-1", "Home", 1000 * elapsed, 1, 9);
            transaction("Visit", 1, 1000 * elapsed + 5, elapsed, 0, 9);
            row("TG 1-1", "Order", 1000 * elapsed + 20, 2, 9);
        }
        int buy = transaction("Buy", 1, 4000, 0, 0, 0);
        row("TG 1-1", "Account", 4040, 0, 0);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(buy));
    }

    /** "Buy" runs twice: the first time with a request, whose row is not in the file, the second time with nothing. */
    @Test
    void withoutIdleTimeAndSubResultsATransactionIsNoStepOfOneOfItsName() {
        kinds = new TransactionKinds(false, true);
        int buy = transaction("Buy", 1, 1000, 0, 0, 0);
        transaction("Buy", 0, 1224, 0, 0, 0);
        kinds.done();
        assertEquals(NOT_KNOWN, kinds.of(buy));
    }

    /** One transaction, "Buy", has its step in the file: so the steps were saved, and "Order" can be the one of "Visit". */
    @Test
    void withoutIdleTimeTheNextRowIsAStepWhereTheFileHasSteps() {
        kinds = new TransactionKinds(false, true);
        int first = transaction("Visit", 1, 1000, 2, 0, 0);
        row("TG 1-1", "Order", 1770, 2, 0);
        transaction("Buy", 1, 1800, 40, 0, 9);
        row("TG 1-1", "Pay", 1810, 40, 9);
        transaction("Visit", 1, 1900, 3, 0, 0);
        row("TG 1-1", "Order", 1905, 1, 0);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(first));
    }

    /**
     * "Address", "Voucher" and "Payment" have no parent sample and run inside "Checkout", which has one. So their rows come
     * before that one's and their steps after it, among those of "Checkout". They do not lack them: they are in the file.
     */
    @Test
    void withoutIdleTimeTransactionsInOneWithAParentSampleDoNotLackTheirSteps() {
        kinds = new TransactionKinds(false, true);
        row("TG 1-1", "Home", 800, 19, 167);
        transaction("Address", 1, 1000, 27, 0, 0);
        transaction("Voucher", 1, 1027, 14, 0, 0);
        transaction("Payment", 2, 1041, 42, 0, 0);
        int checkout = transaction("Checkout", 4, 1000, 83, 0, 0);
        row("TG 1-1", "Find address", 1150, 27, 0);
        row("TG 1-1", "Check voucher", 1330, 14, 0);
        row("TG 1-1", "Card", 1500, 15, 0);
        row("TG 1-1", "Pay", 1670, 27, 0);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(checkout));
        assertEquals(0, kinds.notKnown());
    }

    /** The same two deep: the transaction with the parent sample is not the next one after "Payment". */
    @Test
    void withoutIdleTimeATransactionTwoDeepDoesNotLackItsSteps() {
        kinds = new TransactionKinds(false, true);
        row("TG 1-1", "Home", 900, 19, 167);
        transaction("Payment", 2, 1000, 30, 0, 0);
        transaction("Order", 2, 1000, 30, 0, 0);
        int visit = transaction("Visit", 2, 1000, 30, 0, 0);
        row("TG 1-1", "Card", 1000, 12, 0);
        row("TG 1-1", "Pay", 1012, 18, 0);
        row("TG 1-1", "Logout", 1100, 5, 167);
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(visit));
    }

    /** One user's first run was stopped before the steps of "Buy" were written, and the same run follows in the file. */
    @Test
    void withoutIdleTimeOneTransactionWithoutItsStepsDoesNotTurnTheOthersOver() {
        kinds = new TransactionKinds(false, true);
        row("TG 1-1", "Home", 900, 19, 167);
        int stopped = transaction("Buy", 2, 1000, 60, 0, 0);
        int[] others = new int[2];
        for (int i = 0; i < 2; i++) {
            long start = 90_000 + 1000 * i;
            row("TG 1-1", "Home", start - 200, 25, 167);
            others[i] = transaction("Buy", 2, start, 62, 0, 0);
            row("TG 1-1", "Cart", start + 150, 30, 0);
            row("TG 1-1", "Pay", start + 320, 32, 0);
        }
        kinds.done();
        assertEquals(HOLDS_NOTHING, kinds.of(stopped));
        assertEquals(HOLDS_THE_NEXT, kinds.of(others[0]));
        assertEquals(HOLDS_THE_NEXT, kinds.of(others[1]));
    }

    /** Without the bytes too there are only the times: those of "Visit" add up every time, those of "Checkout" do not. */
    @Test
    void withoutIdleTimeAndBytesStepsAreKnownByTimesThatAlwaysAddUp() {
        kinds = new TransactionKinds(false, true);
        int[] visits = new int[2];
        for (int i = 0; i < 2; i++) {
            visits[i] = transaction("Visit", 1, 1000 + 1000 * i, 2 + i, 0, 0);
            row("TG 1-1", "Order", 1040 + 1000 * i, 2 + i, 0);
            transaction("Checkout", 1, 1100 + 1000 * i, 2, 0, 0);
            row("TG 1-1", "Pay", 1140 + 1000 * i, 5, 0);
        }
        kinds.done();
        assertEquals(HOLDS_THE_NEXT, kinds.of(visits[0]));
        assertEquals(HOLDS_THE_NEXT, kinds.of(visits[1]));
    }

    private int checkoutBesideALongRequest(long earlier) {
        row("TG 1-2", "Search", 900, 600, 7);
        int checkout = transaction("Checkout", 2, 1000, 20, 1, 9);
        row("TG 1-1", "Cart", 1001, 10, 4);
        row("TG 1-1", "Pay", 1011, 10, 5);
        row("TG 1-2", "Search", 1600 - earlier, 10 + earlier, 7);
        kinds.done();
        return checkout;
    }

    @Test
    void theNextRunInTheFileTakesNoPlaceOfATransactionThatWasCutOff() {
        TransactionRows rows = new TransactionRows(java.util.Set.of("Checkout"));
        String message = "Number of samples in transaction : 3, number of failing samples : 0";
        rows.parentOf("TG 1-1", "Checkout", message, 1000, 300, 0, 1, HOLDS_THE_NEXT);
        assertEquals("Checkout", rows.parentOf("TG 1-1", "Cart", "OK", 1000, 100, 0, 1).parent);
        // The engine was killed here; the next run has the same thread names
        assertEquals(null, rows.parentOf("TG 1-1", "Home", "OK", 90_000, 100, 0, 1));
        assertEquals(null, rows.parentOf("TG 1-1", "Home", "OK", 90_100, 100, 0, 1));
    }
}
