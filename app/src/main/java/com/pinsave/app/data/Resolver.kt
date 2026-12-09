package com.pinsave.app.data

/** Routes a link to the right platform resolver. */
object Resolver {
    suspend fun resolve(link: String, igCookie: String?): PinInfo {
        val l = PinResolver.extractLink(link)
            ?: throw IllegalArgumentException("That doesn't look like a Pinterest or Instagram link")
        return if (InstaResolver.isInstaLink(l)) InstaResolver.resolve(l, igCookie) else PinResolver.resolve(l)
    }
}
