package io.emansec.hex.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

class MicPrimeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HexVoiceService.startIfPermitted(this)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        fun launchToPrime(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(context, MicPrimeActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        )
                    }
                )
            }
        }
    }
}
