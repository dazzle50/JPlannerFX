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

import java.time.LocalDate;
import java.util.Objects;

import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/********************* Shifts elapsed weeks, months and years on the timeline *********************/
/*************************************************************************************************/

final class ElapsedDateShift
{
  /***************************************** constructor *****************************************/
  private ElapsedDateShift()
  {
    // use static calculations without creating a date-shift object
  }

  /******************************************** shift ********************************************/
  static DateTime shift( DateTime from, TimeSpan duration )
  {
    // shift by elapsed weeks, months or years without consulting any working calendar
    Objects.requireNonNull( duration, "duration" );
    return shift( from, duration.getQuantity(), duration.getUnit() );
  }

  /******************************************** shift ********************************************/
  // only elapsed weeks/months/years belong here; project equivalent days and optional end rounding are separate.
  static DateTime shift( DateTime from, int quantity100ths, Unit unit )
  {
    // shift by elapsed weeks, months or years without consulting any working calendar
    Objects.requireNonNull( from, "from" );
    // validate units even for zero quantities; promote before scaling so signed integer extrema cannot wrap.
    return switch ( Objects.requireNonNull( unit, "unit" ) )
    {
      case WEEKS -> from.plusMilliseconds( weekMillis( quantity100ths ) );
      case MONTHS -> shiftMonths( from, quantity100ths );
      case YEARS -> shiftMonths( from, (long) quantity100ths * 12 );
      default -> throw new IllegalArgumentException( "Calendar shifting supports weeks, months and years only" );
    };
  }

  /**************************************** monthsBetween ***************************************/
  static double monthsBetween( DateTime start, DateTime finish )
  {
    // measure whole months and the fraction between adjacent anniversaries of the original start
    long startMillis = start.toSerialMilliseconds();
    long finishMillis = finish.toSerialMilliseconds();
    long dayMillis = Time.MILLIS_PER_DAY;
    LocalDate startDate = LocalDate.ofEpochDay( Math.floorDiv( startMillis, dayMillis ) );
    LocalDate finishDate = LocalDate.ofEpochDay( Math.floorDiv( finishMillis, dayMillis ) );
    long months = 12L * ( finishDate.getYear() - startDate.getYear() ) + finishDate.getMonthValue()
        - startDate.getMonthValue();
    long time = Math.floorMod( startMillis, dayMillis );

    // the anniversary in the finish month may be later than the represented finish instant
    long anniversary = startDate.plusMonths( months ).toEpochDay() * dayMillis + time;
    if ( anniversary > finishMillis )
    {
      months--;
      anniversary = startDate.plusMonths( months ).toEpochDay() * dayMillis + time;
    }
    if ( anniversary == finishMillis )
      return months;

    // use wide date anchors so the next anniversary may lie beyond the stored date range
    long next = startDate.plusMonths( months + 1 ).toEpochDay() * dayMillis + time;
    return months + ( finishMillis - anniversary ) / (double) ( next - anniversary );
  }

  /**************************************** earliestStart ****************************************/
  static long earliestStart( long floor, long threshold, TimeSpan duration )
  {
    // invert the nonnegative elapsed target on the timeline
    int quantity = duration.getQuantity();
    return switch ( duration.getUnit() )
    {
      case WEEKS -> Math.max( floor, threshold - weekMillis( quantity ) );
      case MONTHS -> earliestMonthStart( floor, threshold, quantity );
      case YEARS -> earliestMonthStart( floor, threshold, (long) quantity * 12 );
      default -> throw new IllegalArgumentException( "Calendar shifting supports weeks, months and years only" );
    };
  }

  /************************************** earliestMonthStart *************************************/
  private static long earliestMonthStart( long floor, long threshold, long months100ths )
  {
    // mapped finish days are nondecreasing even when clamping sends several source days to the same date
    int dayMillis = Time.MILLIS_PER_DAY;
    long targetDay = Math.floorDiv( threshold, dayMillis );
    long low = Math.floorDiv( floor, dayMillis );
    long high = targetDay; // positive durations cannot finish before their source date
    while ( low < high )
    {
      long middle = low + ( high - low ) / 2;
      if ( shiftMonthDay( middle, months100ths ) >= targetDay )
        high = middle;
      else
        low = middle + 1;
    }

    // within the first matching source day, the shift preserves time of day
    long time = shiftMonthDay( low, months100ths ) == targetDay ? Math.floorMod( threshold, dayMillis ) : 0;
    return Math.max( floor, low * dayMillis + time );
  }

  /****************************************** weekMillis *****************************************/
  private static long weekMillis( int quantity100ths )
  {
    // use the same rounded whole-day displacement for forward and inverse week calculations
    long days = roundToWholeDays( (long) quantity100ths * 7 );
    return Math.multiplyExact( days, Time.MILLIS_PER_DAY );
  }

  /***************************************** shiftMonths *****************************************/
  private static DateTime shiftMonths( DateTime from, long months100ths )
  {
    // shift whole and fractional months from the original date, preserving the represented time
    if ( months100ths == 0 )
      return from;

    // anchor equivalent 24:00/00:00 boundaries to the same date, including the one-past-maximum midnight.
    long originalDay = Math.floorDiv( from.toSerialMilliseconds(), Time.MILLIS_PER_DAY );
    long resultDay = shiftMonthDay( originalDay, months100ths );
    return from.plusMilliseconds( Math.multiplyExact( resultDay - originalDay, Time.MILLIS_PER_DAY ) );
  }

  /**************************************** shiftMonthDay *****************************************/
  private static long shiftMonthDay( long originalDay, long months100ths )
  {
    // map the date with whole-month clamping and fractional interpolation before checking stored range
    LocalDate original = LocalDate.ofEpochDay( originalDay );
    long wholeMonths = months100ths / 100;
    long fraction100ths = months100ths % 100;
    long baseDay = original.plusMonths( wholeMonths ).toEpochDay();
    long resultDay = baseDay;

    if ( fraction100ths != 0 )
    {
      // shift both boundaries from the original date; negative fractions travel toward the preceding month.
      // wider temporary dates avoid rejecting a valid result because its interpolation boundary is out of storage.
      long adjacentDay = original.plusMonths( wholeMonths + Long.signum( fraction100ths ) ).toEpochDay();
      resultDay += roundToWholeDays( Math.abs( fraction100ths ) * ( adjacentDay - baseDay ) );
    }

    return resultDay;
  }

  /*************************************** roundToWholeDays **************************************/
  private static long roundToWholeDays( long days100ths )
  {
    // round signed day hundredths to the nearest whole day, with ties away from zero
    // numerators are bounded by signed integer inputs; truncation with a signed half rounds ties away from zero.
    return ( days100ths + ( days100ths < 0 ? -50 : 50 ) ) / 100;
  }
}
