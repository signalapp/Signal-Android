package org.thoughtcrime.securesms.profiles.manage

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test

class UsernameRepositoryTest {
  @Test
  fun parseLink_one_character_base64_ref() {
    val url = "https://signal.me/#eu/A"
    assertThat(UsernameRepository.parseLink(url)).isNull()
  }

  @Test
  fun `primary device can check username consistency before any storage sync`() {
    assertThat(UsernameRepository.canCheckUsernameConsistency(isLinkedDevice = false, lastStorageSyncTime = 0L)).isTrue()
  }

  @Test
  fun `linked device cannot check username consistency before its first storage sync`() {
    assertThat(UsernameRepository.canCheckUsernameConsistency(isLinkedDevice = true, lastStorageSyncTime = 0L)).isFalse()
  }

  @Test
  fun `linked device can check username consistency after a storage sync`() {
    assertThat(UsernameRepository.canCheckUsernameConsistency(isLinkedDevice = true, lastStorageSyncTime = 1000L)).isTrue()
  }
}
