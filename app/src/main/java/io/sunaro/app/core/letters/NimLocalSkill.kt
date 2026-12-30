// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.PhysicalNode

/** Local panels and previews shared by Home and Nim. Mail and app handoffs belong to NimRegistry. */
internal sealed interface NimLocalSkill {
    class Memory(val command: NimMemoryCommand) : NimLocalSkill
    class Routine(val command: RoutineCommand) : NimLocalSkill
    class Project(val command: ContinuityCommand) : NimLocalSkill
    class Note(val command: NoteCommand) : NimLocalSkill
    class Home(val command: NimHome) : NimLocalSkill
    class HomeIssue(val message: String) : NimLocalSkill
    class Connector(val command: NimConnectorCommands.ConnectorCommand) : NimLocalSkill

    companion object {
        fun parse(text: String, nodes: List<PhysicalNode>, discovery: DiscoveryState): NimLocalSkill? {
            // Exact connector requests such as 预览表单 take precedence over the general 预览… routine.
            NimConnectorCommands.parseDirect(text)?.let { return Connector(it) }
            NimMemoryCommand.parse(text)?.let { return Memory(it) }
            NimRoutines.parse(text)?.let { return Routine(it) }
            ProjectContinuity.parse(text)?.let { return Project(it) }
            NoteContinuity.parseCommand(text)?.let { return Note(it) }
            NimHome.parse(text, nodes)?.let { return Home(it) }
            return NimHome.issueNotice(text, nodes, discovery)?.let(::HomeIssue)
        }

        fun errand(text: String, allowPlans: Boolean, strings: (Int) -> String): NimErrand? =
            LocalInitiative.checklist(text, allowPlans, strings) ?: NimErrand.from(text, System.currentTimeMillis())
    }
}
