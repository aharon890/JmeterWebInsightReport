package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whether a "Home-0" at the end of a "Home" is a part of it, or the plan's next sampler: what the whole file says (F-861). */
class FirstSubResultsTest {

    private final FirstSubResults firsts = new FirstSubResults();

    /** A request that ended at 1000, and the row after it. */
    private void read(String thread, String request, String label, long start, long end) {
        firsts.read(row(thread, request, 900, 1000), row(thread, label, start, end));
    }

    private static TransactionKinds.Row row(String thread, String label, long start, long end) {
        return new TransactionKinds.Row(2, thread, label, "OK", "200", true, 1, start, end, end - start, 0, 0, 0);
    }

    @Test
    void oneThatStartedInsideItsRequestIsAPartAndSoAreTheOthersOfItsName() {
        read("TG 1-1", "Home", "Home-0", 1000, 1000);
        read("TG 1-2", "Home", "Home-0", 999, 1000);
        assertTrue(firsts.isOne("TG 1-1", "Home-0"));
        assertEquals(0, firsts.notKnown());
    }

    @Test
    void oneThatWentOnAfterTheRequestIsASamplerOfThePlanAndSoAreTheOthersOfItsName() {
        read("TG 1-1", "Home", "Home-0", 1000, 1000);
        read("TG 1-2", "Home", "Home-0", 1000, 1002);
        assertFalse(firsts.isOne("TG 1-1", "Home-0"));
        assertTrue(firsts.isOne("TG 2-1", "Home-0"), "another thread group");
        assertEquals(0, firsts.notKnown());
    }

    @Test
    void whereNoRowTellsItIsTakenForAPartAndCounted() {
        read("TG 1-1", "Home", "Home-0", 1000, 1000);
        // JMeter's clock: a part of 0 ms can be a millisecond off
        read("TG 1-1", "Home", "Home-0", 1001, 1001);
        read("TG 1-1", "Home", "Home-0", 1000, 1001);
        assertTrue(firsts.isOne("TG 1-1", "Home-0"));
        assertEquals(3, firsts.notKnown());
    }

    @Test
    void whereTheRowsSayBothTheMoreAndTheClearerOnesDecideAndTheRestIsCounted() {
        read("TG 1-1", "Home", "Home-0", 1000, 1000);
        read("TG 1-1", "Home", "Home-0", 1003, 1003);
        for (int i = 0; i < 12; i++) {
            read("TG 1-1", "Home", "Home-0", 999, 1000);
        }
        assertTrue(firsts.isOne("TG 1-1", "Home-0"));
        assertEquals(1, firsts.notKnown());
        read("TG 1-1", "Home", "Home-0", 999, 1000);
        assertEquals(0, firsts.notKnown(), "one row in fourteen is the clock's");
    }

    @Test
    void aNameWithANumberOfItsOwnIsKnownByTheOthers() {
        read("TG 1-1", "Order 9", "Order 9-0", 999, 1000);
        read("TG 1-1", "Order 10", "Order 10-0", 1000, 1000);
        read("TG 1-1", "Item 9", "Item 9-0", 1000, 1009);
        read("TG 1-1", "Item 10", "Item 10-0", 1000, 1000);
        assertTrue(firsts.isOne("TG 1-1", "Order 10-0"));
        assertFalse(firsts.isOne("TG 1-1", "Item 10-0"));
        assertEquals(0, firsts.notKnown());
    }

    @Test
    void aRowThatIsNotNamedAfterTheOneBeforeItSaysNothing() {
        read("TG 1-1", "Next", "Home-0", 1000, 1009);
        read("TG 1-1", "Home", "Home-1", 1000, 1009);
        read("TG 1-1", "Home", "Home", 1000, 1009);
        assertTrue(firsts.isOne("TG 1-1", "Home-0"));
        assertEquals(0, firsts.notKnown());
    }

    private static ReportData parsed(Path folder, char delimiter, String... rows) throws IOException {
        Path file = folder.resolve("results.jtl");
        String text = "timeStamp,elapsed,label,responseCode,threadName,success\n" + String.join("\n", rows) + "\n";
        Files.writeString(file, text.replace(',', delimiter));
        return new JtlParser().parse(file.toFile(), "parts");
    }

    /** Whatever stands between the fields: looked for with a comma, a file saved with another delimiter lost samples (F-293). */
    @Test
    void aFileWithoutTransactionsAndMessagesIsReadForThemToo(@TempDir Path folder) throws IOException {
        for (char delimiter : new char[]{',', ';', '\t'}) {
            String saved = "saved with '" + delimiter + "': ";
            ReportData once = parsed(folder, delimiter,
                    "1700000000000,50,Home,200,TG 1-1,true", "1700000000050,0,Home-0,200,TG 1-1,true");
            assertEquals(1, once.getWholeRun().getSampleCount(), saved);
            assertEquals(1, once.getMetadata().getTransactionsNotKnown(), saved + "a run this short does not tell: the note says so");

            ReportData twice = parsed(folder, delimiter,
                    "1700000000000,50,Home,200,TG 1-1,true", "1700000000000,70,Other,200,TG 1-2,true",
                    "1700000000052,3,Home-0,200,TG 1-1,true",
                    "1700000000100,50,Home,200,TG 1-1,true", "1700000000150,0,Home-0,200,TG 1-1,true");
            assertEquals(5, twice.getWholeRun().getSampleCount(), saved + "the first one went on after its request");
            assertEquals(0, twice.getMetadata().getTransactionsNotKnown(), saved);
        }
    }
}
