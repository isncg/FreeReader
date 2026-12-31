package com.freereader.android.core.tests;

/** JVM 断言入口：tools/run-tests.sh 编译 core + tests 后运行。 */
public final class TestRun {

    private TestRun() {
    }

    public static void main(String[] args) {
        runSuite("encoding", TestEncoding::run);
        runSuite("text", TestText::run);
        runSuite("paginator", TestPaginator::run);
        runSuite("finder", TestFinder::run);
        runSuite("agent", TestAgent::run);
        runSuite("subscription", TestSubscription::run);
        runSuite("responses", TestChatGptResponses::run);
        runSuite("transcript", TestTranscript::run);
        runSuite("history", TestChatStore::run);
        runSuite("markdown", TestMarkdown::run);
        runSuite("tts", TestTts::run);
        runSuite("archive", TestArchive::run);
        runSuite("epub", TestEpub::run);
        runSuite("grouping", TestGrouping::run);
        runSuite("progress", TestProgressIo::run);
        runSuite("excerpt", TestExcerpt::run);
        runSuite("pdf", TestPdf::run);
        runSuite("pdflinks", TestPdfLinks::run);

        System.out.println();
        System.out.println("checks=" + TestUtil.checks + " failures=" + TestUtil.failures);
        if (TestUtil.failures > 0) {
            System.out.println("FAILED");
            System.exit(1);
        }
        System.out.println("ALL PASS");
    }

    private static void runSuite(String name, Runnable r) {
        int before = TestUtil.checks;
        int failedBefore = TestUtil.failures;
        long t0 = System.nanoTime();
        try {
            r.run();
        } catch (Throwable t) {
            TestUtil.failures++;
            System.out.println("  FAIL: suite " + name + " threw " + t);
            t.printStackTrace(System.out);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("[" + name + "] checks=" + (TestUtil.checks - before)
                + " failures=" + (TestUtil.failures - failedBefore) + " (" + ms + " ms)");
    }
}
