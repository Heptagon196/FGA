package io.github.fate_grand_automata.scripts.supportSelection

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.modules.BattleRunPlanHolder
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.lib_automata.Region
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

@ScriptScope
class PreferredSupportSelection private constructor(
    private val planHolder: BattleRunPlanHolder?,
    private val fallbackSupportPrefs: ISupportPreferences?,
    api: IFgoAutomataApi,
    private val boundsFinder: SupportBoundsFinder,
    private val friendChecker: SupportFriendChecker,
    private val grandChecker: SupportSelectionGrandChecker,
    private val servantSelection: ServantSelection,
    private val ceSelection: CESelection,
    private val friendSelection: FriendSelection,
) : SupportSelectionProvider,
    IFgoAutomataApi by api {
    @Inject
    constructor(
        planHolder: BattleRunPlanHolder,
        api: IFgoAutomataApi,
        boundsFinder: SupportBoundsFinder,
        friendChecker: SupportFriendChecker,
        grandChecker: SupportSelectionGrandChecker,
        servantSelection: ServantSelection,
        ceSelection: CESelection,
        friendSelection: FriendSelection,
    ) : this(
        planHolder = planHolder,
        fallbackSupportPrefs = null,
        api = api,
        boundsFinder = boundsFinder,
        friendChecker = friendChecker,
        grandChecker = grandChecker,
        servantSelection = servantSelection,
        ceSelection = ceSelection,
        friendSelection = friendSelection,
    )

    constructor(
        supportPrefs: ISupportPreferences,
        api: IFgoAutomataApi,
        boundsFinder: SupportBoundsFinder,
        friendChecker: SupportFriendChecker,
        grandChecker: SupportSelectionGrandChecker,
        servantSelection: ServantSelection,
        ceSelection: CESelection,
        friendSelection: FriendSelection,
    ) : this(
        planHolder = null,
        fallbackSupportPrefs = supportPrefs,
        api = api,
        boundsFinder = boundsFinder,
        friendChecker = friendChecker,
        grandChecker = grandChecker,
        servantSelection = servantSelection,
        ceSelection = ceSelection,
        friendSelection = friendSelection,
    )

    private val supportPrefs: ISupportPreferences
        get() = planHolder?.current?.supportPrefs ?: fallbackSupportPrefs!!

    private data class ScrollBarState(
        val topScrollbar: Boolean = false,
        val movedScrollbar: Boolean = false,
        val bottomScrollbar: Boolean = false,
    ) {
        fun resultWhenNoMatch(): SupportSelectionResult = when {
            topScrollbar -> SupportSelectionResult.ScrollDown
            movedScrollbar && !bottomScrollbar -> SupportSelectionResult.ScrollDown
            else -> SupportSelectionResult.EarlyRefresh
        }
    }

    override fun select(): SupportSelectionResult {
        val activePrefs = supportPrefs
        val servants = activePrefs.preferredServants
        val ces = activePrefs.preferredCEs
        val friendNames = activePrefs.friendNames

        if (servants.isEmpty() && ces.isEmpty()) {
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.SupportSelectionPreferredNotSet)
        }

        return useSameSnapIn {
            if (activePrefs.friendsOnly && !friendChecker.isFriend()) {
                // no friends on screen, so there's no point in scrolling anymore
                return@useSameSnapIn SupportSelectionResult.Refresh
            }

            val matched = boundsFinder.all()
                .firstNotNullOfOrNull { isMatch(it, activePrefs, servants, ces, friendNames) }

            if (matched != null) {
                matched.click()
                SupportSelectionResult.Done
            } else {
                val scrollBarState = readScrollBarState()
                scrollBarState.resultWhenNoMatch()
            }
        }
    }

    private fun readScrollBarState(): ScrollBarState {
        val topScrollbar = images[Images.SupportScrollBarTop] in locations.support.topScrollbarRegion

        if (topScrollbar) return ScrollBarState(topScrollbar = true)

        return ScrollBarState(
            movedScrollbar = images[Images.SupportScrollBarMoved] in locations.support.topScrollbarRegion,
            bottomScrollbar = images[Images.SupportScrollBarBottom] in locations.support.bottomScrollbarRegion,
        )
    }

    private fun isMatch(
        bounds: SupportBounds,
        activePrefs: ISupportPreferences,
        servants: List<String>,
        ces: List<String>,
        friendNames: List<String>,
    ): Region? {
        if (activePrefs.friendsOnly && !friendChecker.isFriend(bounds)) {
            return null
        }

        return if (
            (!activePrefs.grandServant || grandChecker.isGrand(bounds)) &&
            servantSelection.check(servants, bounds) &&
            ceSelection.check(ces, bounds) &&
            (!activePrefs.friendsOnly || friendSelection.check(friendNames, bounds))
        ) {
            bounds.region
        } else {
            null
        }
    }
}
