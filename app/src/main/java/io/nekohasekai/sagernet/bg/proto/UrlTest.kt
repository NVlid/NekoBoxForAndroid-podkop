package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.URL_TEST_TIMEOUT_MS
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity

class UrlTest {

    val link = DataStore.connectionTestURL

    suspend fun doTest(profile: ProxyEntity): Int {
        return TestInstance(profile, link, URL_TEST_TIMEOUT_MS).doTest()
    }

}
