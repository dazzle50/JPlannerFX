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

package rjc.jplanner.storage;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import javax.xml.stream.XMLStreamException;

import rjc.jplanner.plan.Plan;

/*************************************************************************************************/
/*************************** A detached plan and its load diagnostics ****************************/
/*************************************************************************************************/

public record PlanLoadResult( Path source, Plan plan, List<Diagnostic> diagnostics, Exception failure )
{
  // outcomes of reading a complete document or a usable prefix
  public enum Outcome
  {
    LOADED, LOADED_WITH_WARNINGS, RECOVERY_AVAILABLE, FAILED
  }

  // the location, saved value and disposition of an issue found while reading
  public record Diagnostic( String section, String recordId, String field, String savedValue, int line, int column,
      String reason, String action, boolean changedSavedData )
  {
  }

  /***************************************** constructor *****************************************/
  public PlanLoadResult
  {
    // retain an immutable report, allowing a candidate with an error only for explicit XML recovery
    Objects.requireNonNull( source, "source" );
    diagnostics = List.copyOf( diagnostics );
    if ( plan == null && failure == null
        || plan != null && failure != null && ( !( failure instanceof XMLStreamException ) || diagnostics.isEmpty() ) )
      throw new IllegalArgumentException( "A load result requires a plan, a failure, or a reported XML recovery" );
  }

  /******************************************* outcome *******************************************/
  public Outcome outcome()
  {
    // derive the outcome from the candidate and its diagnostics
    if ( plan == null )
      return Outcome.FAILED;
    if ( failure != null )
      return Outcome.RECOVERY_AVAILABLE;
    return diagnostics.isEmpty() ? Outcome.LOADED : Outcome.LOADED_WITH_WARNINGS;
  }

  /*************************************** changedSavedData **************************************/
  public boolean changedSavedData()
  {
    // determine whether the loaded plan differs from the saved data
    return plan != null && ( failure != null || diagnostics.stream().anyMatch( Diagnostic::changedSavedData ) );
  }
}
