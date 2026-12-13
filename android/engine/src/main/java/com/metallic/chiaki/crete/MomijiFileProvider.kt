// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.crete

import androidx.core.content.FileProvider

/** Momiji's log sharing, under a class of its own: CreteOS's built-in clients cannot share one provider entry. */
class MomijiFileProvider : FileProvider()
