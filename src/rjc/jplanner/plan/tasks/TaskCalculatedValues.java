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

package rjc.jplanner.plan.tasks;

import rjc.jplanner.plan.TimeSpan.Unit;

/*************************************************************************************************/
/**************************** Immutable calculated task quantities *******************************/
/*************************************************************************************************/

public final class TaskCalculatedValues
{
  private static final TaskCalculatedValues EMPTY = new TaskCalculatedValues( null, null, null, null ); // unavailable quantities

  private final Double                      m_duration;                                                 // calculated duration in the captured unit, null if
                                                                                                        // unavailable
  private final Unit                        m_durationUnit;                                             // unit of calculated duration, null if unavailable
  private final Double                      m_workMillis;                                               // achieved work in resource-milliseconds, null if
                                                                                                        // unavailable
  private final Double                      m_workDays;                                                 // achieved work in equivalent resource-days, null if
                                                                                                        // unavailable

  /***************************************** constructor *****************************************/
  public TaskCalculatedValues( Double duration, Unit durationUnit, Double workMillis, Double workDays )
  {
    // retain the captured unit with its measurement, independently of later input edits
    if ( ( duration == null ) != ( durationUnit == null ) )
      throw new IllegalArgumentException( "Calculated duration and its unit must both be present or absent" );
    validateQuantity( duration );
    validateQuantity( workMillis );
    validateQuantity( workDays );

    m_duration = duration;
    m_durationUnit = durationUnit;
    m_workMillis = workMillis;
    m_workDays = workDays;
  }

  /******************************************* empty *********************************************/
  public static TaskCalculatedValues empty()
  {
    return EMPTY;
  }

  /**************************************** getDuration ******************************************/
  public Double getDuration()
  {
    return m_duration;
  }

  /************************************** getDurationUnit ****************************************/
  public Unit getDurationUnit()
  {
    return m_durationUnit;
  }

  /**************************************** getWorkMillis ****************************************/
  public Double getWorkMillis()
  {
    return m_workMillis;
  }

  /***************************************** getWorkDays *****************************************/
  public Double getWorkDays()
  {
    return m_workDays;
  }

  /************************************** validateQuantity ***************************************/
  private static void validateQuantity( Double value )
  {
    if ( value != null && ( !Double.isFinite( value ) || value < 0 ) )
      throw new IllegalArgumentException( "Calculated quantities must be finite and non-negative" );
  }
}
