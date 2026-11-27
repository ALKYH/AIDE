package com.alky.aide

import org.junit.Assert.*
import org.junit.Test

class RepositoryDiagnosticsTest {
    @Test fun kotlinAndJavaLocationsResolveToTheCheckout() {
        val file="demo/app/src/main/java/My File.kt"
        val issue=sourceIssue("e: file:///data/tmp/jobs/checkout/demo/app/src/main/java/My%20File.kt:31:7 Unresolved reference: example","demo"){it==file}
        assertEquals(SourceIssue(file,31,7,"Unresolved reference: example"),issue)
        assertEquals(6,sourceIssue("e: app/src/main/java/My File.kt: (14, 6): Missing type","demo"){it==file}?.column)
        val java="app/src/main/java/Example.java"
        assertEquals(SourceIssue(java,12,1,"error: cannot find symbol"),
            sourceIssue("/tmp/checkout/$java:12: error: cannot find symbol",""){it==java})
    }
    @Test fun onlyLinkWorkspaceSources() {
        assertNull(sourceIssue("w: file:///tmp/checkout/File.kt:2:1 Warning",""){true})
        assertNull(sourceIssue("e: ../other/File.kt:2:1 Invalid",""){true})
        assertNull(sourceIssue("e: /opt/libs/File.kt:2:1 Missing type",""){true})
        assertNull(sourceIssue("e: file:///tmp/checkout/Unknown.kt:2:1 Invalid",""){false})
    }
}
