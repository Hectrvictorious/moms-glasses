package com.macedonga.visor.band

import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * What sharing waits on: whether it is on, the band's link is up, the glasses' link is up. Up or not, never each state
 * on the way: a band link that keeps trying (CONNECTING, LOST, CONNECTING) every few seconds would otherwise restart
 * the wait for the band each time, and sharing would never give the band back to the Display.
 */
internal fun shareInputs(share: Flow<Boolean>, band: Flow<LinkState>, glasses: Flow<LinkState>): Flow<Triple<Boolean, Boolean, Boolean>> =
    combine(share, band.map { it == LinkState.READY }, glasses.map { it == LinkState.READY }, ::Triple).distinctUntilChanged()
