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

package rjc.jplanner.plan.calendars;

import java.util.Objects;
import java.util.function.DoubleConsumer;

import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.DayType.Direction;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************** Working-time calculations using the day type for each date *****************/
/*************************************************************************************************/

@FunctionalInterface
public interface WorkingCalendar
{
  /***************************************** getDayType ******************************************/
  DayType getDayType( Date date );

  /************************************** nextWorkingStart ***************************************/
  // find the earliest working start in [from, limit]; null means none within that interval.
  default DateTime nextWorkingStart( DateTime from, DateTime limit )
  {
    // scan dates forward to find the first working start within the limit
    validateSearch( from, limit, Direction.FORWARD );
    long last = limit.toSerialMilliseconds();
    Date date = from.getDate();
    Time time = from.getTime();

    while ( true )
    {
      Time start = getDayType( date ).nextWorkingStart( time );
      if ( start != null )
      {
        DateTime result = DateTime.of( date, start );
        return result.toSerialMilliseconds() <= last ? result : null;
      }

      // allow a start at the next midnight when it is exactly the inclusive limit.
      long nextMidnight = ( (long) date.getEpochDay() + 1 ) * Time.MILLIS_PER_DAY;
      if ( date.equals( Date.MAX_VALUE ) || nextMidnight > last )
        return null;
      date = date.plusDays( 1 );
      time = Time.MIN_VALUE;
    }
  }

  /************************************ previousWorkingFinish ************************************/
  // find the latest working finish in [limit, from]; null does not prove global impossibility.
  default DateTime previousWorkingFinish( DateTime from, DateTime limit )
  {
    // scan dates backward to find the last working finish within the limit
    validateSearch( from, limit, Direction.BACKWARD );
    long first = limit.toSerialMilliseconds();
    Date date = from.getDate();
    Time time = from.getTime();

    while ( true )
    {
      Time finish = getDayType( date ).previousWorkingFinish( time );
      if ( finish != null )
      {
        DateTime result = DateTime.of( date, finish );
        return result.toSerialMilliseconds() >= first ? result : null;
      }

      // the previous date's 24:00 is the same instant as this date's 00:00.
      long midnight = (long) date.getEpochDay() * Time.MILLIS_PER_DAY;
      if ( date.equals( Date.MIN_VALUE ) || midnight < first )
        return null;
      date = date.plusDays( -1 );
      time = Time.MAX_VALUE;
    }
  }

  /************************************ workingMillisBetween *************************************/
  // sum working time across dates; reversing the endpoints negates the result.
  default long workingMillisBetween( DateTime from, DateTime to )
  {
    // clip each day's working time to the requested interval and sum it in milliseconds
    long first = Objects.requireNonNull( from, "from" ).toSerialMilliseconds();
    long last = Objects.requireNonNull( to, "to" ).toSerialMilliseconds();
    if ( first > last )
      return -workingMillisBetween( to, from );

    long total = 0;
    while ( first < last )
    {
      DateTime position = DateTime.ofSerialMilliseconds( first );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      long end = Math.min( last, midnight + Time.MILLIS_PER_DAY );
      Time finish = Time.ofMilliseconds( (int) ( end - midnight ) );
      total += getDayType( position.getDate() ).workingMillisBetween( position.getTime(), finish );
      first = end;
    }
    return total;
  }

  /************************************ equivalentDaysBetween ************************************/
  // each date supplies its own weight, including exceptions and partial working days.
  default double equivalentDaysBetween( DateTime from, DateTime to )
  {
    // sum calendar-weighted working time over the requested interval
    long first = Objects.requireNonNull( from, "from" ).toSerialMilliseconds();
    long last = Objects.requireNonNull( to, "to" ).toSerialMilliseconds();
    if ( first > last )
      return -equivalentDaysBetween( to, from );

    double total = 0.0;
    double correction = 0.0;
    while ( first < last )
    {
      DateTime position = DateTime.ofSerialMilliseconds( first );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      long end = Math.min( last, midnight + Time.MILLIS_PER_DAY );
      Time finish = Time.ofMilliseconds( (int) ( end - midnight ) );
      double days = getDayType( position.getDate() ).equivalentDaysBetween( position.getTime(), finish );

      // compensate summation so small daily contributions are not repeatedly lost to rounding.
      double adjusted = days - correction;
      double next = total + adjusted;
      correction = ( next - total ) - adjusted;
      total = next;
      first = end;
    }
    return total;
  }

  /************************************ advanceWorkingMillis *************************************/
  // advance a non-negative amount in the requested direction, including completion at limit.
  // zero preserves from; null means insufficient work before the limit, not global impossibility.
  default DateTime advanceWorkingMillis( DateTime from, long amount, Direction direction, DateTime limit )
  {
    // consume working milliseconds across dates in the requested direction
    validateSearch( from, limit, direction );
    if ( amount < 0 )
      throw new IllegalArgumentException( "Working amount must not be negative" );
    if ( amount == 0 )
      return from;

    boolean forward = direction == Direction.FORWARD;
    long last = limit.toSerialMilliseconds();
    Date date = from.getDate();
    Time time = from.getTime();
    while ( true )
    {
      long midnight = (long) date.getEpochDay() * Time.MILLIS_PER_DAY;
      int boundary = (int) ( forward ? Math.min( Time.MILLIS_PER_DAY, last - midnight )
          : Math.max( 0, last - midnight ) );
      DayType day = getDayType( date );
      int capacity = Math.abs( day.workingMillisBetween( time, Time.ofMilliseconds( boundary ) ) );
      if ( amount <= capacity )
        return DateTime.of( date, day.advanceWorkingMillis( time, (int) amount, direction ) );
      amount -= capacity;

      // check the limit before stepping, including the minimum/maximum representable dates.
      if ( midnight + boundary == last || date.equals( forward ? Date.MAX_VALUE : Date.MIN_VALUE ) )
        return null;
      date = date.plusDays( forward ? 1 : -1 );
      time = forward ? Time.MIN_VALUE : Time.MAX_VALUE;
    }
  }

  /************************************ advanceEquivalentDays ************************************/
  // advance entered hundredths of equivalent days, rounding only the final completion forward to a millisecond.
  // zero preserves from; null means insufficient progress within the inclusive limit, not impossibility.
  default DateTime advanceEquivalentDays( DateTime from, int quantity100ths, DateTime limit )
  {
    // calculate the represented finish when the caller only needs the date
    return advanceEquivalentDays( from, quantity100ths, limit, null );
  }

  /************************************ advanceEquivalentDays ************************************/
  // report the productive fraction when completion falls inside the final represented millisecond.
  default DateTime advanceEquivalentDays( DateTime from, int quantity100ths, DateTime limit,
      DoubleConsumer fractionalCompletion )
  {
    // advance a duration target and optionally return its fractional work credit
    return searchEquivalentDays( from, quantity100ths, Direction.FORWARD, limit, false, fractionalCompletion );
  }

  /************************************ shiftEquivalentDays **************************************/
  // shift a signed offset within the exact search limit, then round the boundary toward later time.
  default DateTime shiftEquivalentDays( DateTime from, int quantity100ths, DateTime limit )
  {
    // use the forward calculation for lags and promote before taking the magnitude of a lead
    if ( quantity100ths >= 0 )
      return advanceEquivalentDays( from, quantity100ths, limit );
    return searchEquivalentDays( from, -(long) quantity100ths, Direction.BACKWARD, limit, false, null );
  }

  /************************************ latestEquivalentDayStart *********************************/
  default DateTime latestEquivalentDayStart( DateTime finish, int quantity100ths, DateTime floor )
  {
    // find the latest millisecond with sufficient weighted work up to the inclusive finish fence
    return searchEquivalentDays( finish, quantity100ths, Direction.BACKWARD, floor, true, null );
  }

  /************************************ searchEquivalentDays *************************************/
  private DateTime searchEquivalentDays( DateTime from, long quantity100ths, Direction direction, DateTime limit,
      boolean floorBackwardBoundary, DoubleConsumer fractionalCompletion )
  {
    // consume the offset using calendar weights and available working time in either direction
    validateSearch( from, limit, direction );
    if ( quantity100ths < 0 )
      throw new IllegalArgumentException( "Equivalent-day quantity must not be negative" );
    if ( quantity100ths == 0 )
      return from;

    boolean forward = direction == Direction.FORWARD;
    long last = limit.toSerialMilliseconds();
    Date date = from.getDate();
    Time time = from.getTime();
    long scaleMillis = 0;
    long remaining = 0;
    while ( true )
    {
      long midnight = (long) date.getEpochDay() * Time.MILLIS_PER_DAY;
      int boundary = (int) ( forward ? Math.min( Time.MILLIS_PER_DAY, last - midnight )
          : Math.max( 0, last - midnight ) );
      DayType day = getDayType( date );
      int available = Math.abs( day.workingMillisBetween( time, Time.ofMilliseconds( boundary ) ) );
      int weight100ths = day.getEquivalentDayHundredths();
      if ( available > 0 && weight100ths > 0 )
      {
        if ( scaleMillis == 0 )
        {
          // only the first contributing date can be partial before another date is visited.
          // retain its working-day denominator so intervening whole dates subtract exact integer amounts.
          scaleMillis = day.getWorkingMillis();
          remaining = quantity100ths * scaleMillis;
          long capacity = (long) weight100ths * available;
          if ( remaining <= capacity )
            return equivalentDayBoundary( date, time, day, remaining, weight100ths, direction, floorBackwardBoundary,
                fractionalCompletion );
          remaining -= capacity;
        }
        else
        {
          long capacity = weight100ths * scaleMillis;
          if ( remaining <= capacity )
          {
            // this product is at most 999 * MILLIS_PER_DAY squared, which fits in a long.
            long required = remaining * day.getWorkingMillis();
            if ( required > capacity * available )
              return null;
            return equivalentDayBoundary( date, time, day, required, capacity, direction, floorBackwardBoundary,
                fractionalCompletion );
          }
          remaining -= capacity;
        }
      }

      // check the fence before stepping, including stored 24:00 and the representable date extremes
      if ( midnight + boundary == last || date.equals( forward ? Date.MAX_VALUE : Date.MIN_VALUE ) )
        return null;
      date = date.plusDays( forward ? 1 : -1 );
      time = forward ? Time.MIN_VALUE : Time.MAX_VALUE;
    }
  }

  /************************************ equivalentDayBoundary ************************************/
  private static DateTime equivalentDayBoundary( Date date, Time time, DayType day, long numerator, long denominator,
      Direction direction, boolean floorBackwardBoundary, DoubleConsumer fractionalCompletion )
  {
    // find the last millisecond touched in the direction of travel
    int millis = (int) Math.ceilDiv( numerator, denominator );
    DateTime boundary = DateTime.of( date, day.advanceWorkingMillis( time, millis, direction ) );
    long fraction = numerator % denominator;
    if ( fraction == 0 )
      return boundary;

    // round a lead up within its work period; an inverse start must leave enough progress before the fence
    if ( direction == Direction.BACKWARD )
      return floorBackwardBoundary ? boundary : boundary.plusMilliseconds( 1 );
    if ( fractionalCompletion != null )
      fractionalCompletion.accept( (double) fraction / denominator );
    return boundary;
  }

  /*************************************** validateSearch ****************************************/
  // compare timeline positions so 24:00 and the following 00:00 share the same bound.
  private static void validateSearch( DateTime from, DateTime limit, Direction direction )
  {
    // verify that the search limit lies in the requested direction
    long start = Objects.requireNonNull( from, "from" ).toSerialMilliseconds();
    long end = Objects.requireNonNull( limit, "limit" ).toSerialMilliseconds();
    Objects.requireNonNull( direction, "direction" );
    if ( direction == Direction.FORWARD ? end < start : end > start )
      throw new IllegalArgumentException( "Search limit is opposite to the requested direction" );
  }
}
