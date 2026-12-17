/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import rjc.jplanner.plan.tasks.SummaryLinks;
import rjc.jplanner.plan.tasks.Task;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/*********************** Bounds and withheld dates for one summary replay ************************/
/*************************************************************************************************/

final class SummaryProfile
{
  final Map<Task, DateTime>          m_starts          = new IdentityHashMap<>();                              // additional leaf start floors
  final Map<Task, DateTime>          m_finishes        = new IdentityHashMap<>();                              // additional leaf finish bounds
  final Map<Task, Blocked>           m_blocked         = new IdentityHashMap<>();                              // leaves awaiting an incoming start
  final Map<Task, Blocked>           m_finishBlocked   = new IdentityHashMap<>();                              // leaves awaiting an incoming finish
  final Map<Task, String>            m_startIssues     = new IdentityHashMap<>();                              // unavailable summary starts
  final Map<Task, String>            m_finishIssues    = new IdentityHashMap<>();                              // unavailable summary finishes
  final Map<Task, SummaryLinks.Link> m_startBlockers   = new IdentityHashMap<>();                              // links that actually blocked candidate starts
  final Set<Task>                    m_horizonFailures = Collections.newSetFromMap( new IdentityHashMap<>() ); // boundaries beyond the horizon

  // an incoming link that withholds a boundary, with its separate display explanation
  record Blocked( SummaryLinks.Link link, String message )
  {
  }
}
