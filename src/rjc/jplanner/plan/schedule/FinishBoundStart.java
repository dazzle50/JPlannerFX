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

import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.calendars.WorkingCalendar;
import rjc.jplanner.plan.days.DayType.Direction;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/********************* Finds the earliest start that can meet a finish bound *********************/
/*************************************************************************************************/

final class FinishBoundStart
{
  /***************************************** constructor *****************************************/
  private FinishBoundStart()
  {
    // use static calculations without creating a search object
  }

  /******************************************* earliest ******************************************/
  static DateTime earliest( DateTime floor, DateTime required, TimeSpan duration, long workingMillis, TimeSpan rounding,
      DateTime limit, WorkingCalendar calendar )
  {
    // find the first normal finish that meets the bound after rounding
    long first = floor.toSerialMilliseconds();
    long threshold = normalThreshold( first, required.toSerialMilliseconds(), rounding );
    if ( workingMillis < 0 && duration.getUnit() != Unit.DAYS )
      return earliestElapsed( floor, threshold, duration, rounding, limit );
    if ( threshold == first )
      return floor;
    if ( duration.getQuantity() == 0 )
      return DateTime.ofSerialMilliseconds( threshold );

    // work backward from the last failing finish, then step past the latest start that can reach it
    DateTime fence = DateTime.ofSerialMilliseconds( threshold - 1 );
    DateTime lastFailingStart = duration.getUnit() == Unit.DAYS
        ? calendar.latestEquivalentDayStart( fence, duration.getQuantity(), floor )
        : calendar.advanceWorkingMillis( fence, workingMillis, Direction.BACKWARD, floor );
    return lastFailingStart == null ? floor : lastFailingStart.plusMilliseconds( 1 );
  }

  /**************************************** earliestElapsed **************************************/
  private static DateTime earliestElapsed( DateTime floor, long threshold, TimeSpan duration, TimeSpan rounding,
      DateTime limit )
  {
    // find the earliest start meeting the finish bound using the elapsed calendar rules
    long first = floor.toSerialMilliseconds();
    long start = ElapsedDateShift.earliestStart( first, threshold, duration );
    if ( start != first || duration.getUnit() == Unit.WEEKS )
      return floor.plusMilliseconds( start - first );

    // a late floor on a clamped day can finish later than a start on the next day
    long nextDay = first - Math.floorMod( first, Time.MILLIS_PER_DAY ) + Time.MILLIS_PER_DAY;
    if ( nextDay <= limit.toSerialMilliseconds() && !fitsHorizon( floor, duration, rounding, limit ) )
    {
      // after the floor day, each day's earliest acceptable finish is nondecreasing
      long next = ElapsedDateShift.earliestStart( nextDay, Math.max( nextDay, threshold ), duration );
      DateTime alternative = DateTime.ofSerialMilliseconds( next );
      if ( fitsHorizon( alternative, duration, rounding, limit ) )
        return alternative;
    }

    // retain the ordinary candidate for the existing cutoff diagnostics and partial work policy
    return floor;
  }

  /****************************************** fitsHorizon *****************************************/
  private static boolean fitsHorizon( DateTime start, TimeSpan duration, TimeSpan rounding, DateTime limit )
  {
    // probe an elapsed window without staging its dates or allocation
    try
    {
      DateTime finish = ElapsedDateShift.shift( start, duration );
      return EndRounding.roundUp( finish, rounding ).toSerialMilliseconds() <= limit.toSerialMilliseconds();
    }
    catch ( ArithmeticException overflow )
    {
      return false;
    }
  }

  /**************************************** normalThreshold **************************************/
  static long normalThreshold( long low, long high, TimeSpan rounding )
  {
    // find the first normal finish in [low, high] that rounds to the required finish at high or later
    if ( rounding == null )
      return high;
    long required = high;
    while ( low < high )
    {
      long middle = low + ( high - low ) / 2;
      boolean reachesBound;
      try
      {
        reachesBound = EndRounding.roundUp( DateTime.ofSerialMilliseconds( middle ), rounding )
            .toSerialMilliseconds() >= required;
      }
      catch ( ArithmeticException overflow )
      {
        // rounding beyond the stored range also crosses the bound; the forward check handles the overflow
        reachesBound = true;
      }

      if ( reachesBound )
        high = middle;
      else
        low = middle + 1;
    }
    return low;
  }
}
