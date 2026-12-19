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

import java.math.BigInteger;
import java.util.Objects;
import java.util.function.IntConsumer;

import rjc.jplanner.plan.TimeSpan;

/*************************************************************************************************/
/******************* Converts time targets and tracks resource work to completion ****************/
/*************************************************************************************************/

final class IntervalProgress
{
  private static final long MAX_EXACT_MILLIS = 1L << 53; // largest exact whole-millisecond double value

  // completion within a supplied interval and whether its last millisecond is partly productive.
  record WorkBoundary( long offsetMillis, boolean fractional )
  {
  }

  // productive work in the final millisecond, apportioned by each resource's share of the combined rate
  record WorkFraction( long work100, long rate100 )
  {
    /************************************** credit ***********************************************/
    double credit( int allocation100 )
    {
      // convert only the final proportional credit to the allocation store's work units
      return (double) work100 * allocation100 / rate100 / 100.0;
    }
  }

  // tracks a work target across successive intervals
  static final class WorkTarget
  {
    private long m_remainingWork100; // uncredited work in hundredths of a resource-millisecond

    /**************************************** constructor ****************************************/
    WorkTarget( long targetWorkMillis )
    {
      // scale the whole-millisecond target without exceeding the long range
      if ( targetWorkMillis < 0 || targetWorkMillis > MAX_EXACT_MILLIS )
        throw new IllegalArgumentException( "Work target must be non-negative and exactly representable" );

      m_remainingWork100 = targetWorkMillis * 100;
    }

    /************************************** remainingWork100 *************************************/
    long remainingWork100()
    {
      // expose the measured remainder for an unfinished-work warning
      return m_remainingWork100;
    }

    /************************************** findCompletion ****************************************/
    WorkBoundary findCompletion( long elapsedMillis, long rate100 )
    {
      // divide before multiplying so a long interval or a large combined rate cannot overflow
      if ( m_remainingWork100 == 0 )
        return new WorkBoundary( 0, false );
      if ( rate100 == 0 )
        return null;

      long fullMillis = m_remainingWork100 / rate100;
      boolean fractional = m_remainingWork100 % rate100 != 0;
      long completion = fractional ? fullMillis + 1 : fullMillis;
      return completion <= elapsedMillis ? new WorkBoundary( completion, fractional ) : null;
    }

    /************************************** commitInterval ****************************************/
    WorkFraction commitInterval( long elapsedMillis, long rate100, boolean clipped )
    {
      // the selected interval cannot pass completion, so its full milliseconds fit within the remaining work
      long fullMillis = clipped ? elapsedMillis - 1 : elapsedMillis;
      m_remainingWork100 -= rate100 * fullMillis;
      if ( !clipped )
        return null;

      var fraction = new WorkFraction( m_remainingWork100, rate100 );
      m_remainingWork100 = 0;
      return fraction;
    }
  }

  // proposed clock update kept private until every resource's interval has been admitted
  record ExactWorkUpdate( ExactFraction remaining, ExactFraction finalFraction )
  {
  }

  // tracks work when grants or equivalent-day rates require exact fractions
  static final class ExactWorkTarget
  {
    private ExactFraction m_remaining; // outstanding work in the same units as the rate times elapsed milliseconds

    /**************************************** constructor ****************************************/
    ExactWorkTarget( long target )
    {
      // initialise the exact clock for a whole resource-millisecond target
      this( ExactFraction.of( target, 1 ) );
    }

    /**************************************** constructor ****************************************/
    ExactWorkTarget( ExactFraction target )
    {
      // start with work in the same units as the exact earning rate
      m_remaining = target;
    }

    /*************************************** remainingWork ****************************************/
    ExactFraction remainingWork()
    {
      // expose the measured remainder without changing the work clock
      return m_remaining;
    }

    /************************************** findCompletion ****************************************/
    WorkBoundary findCompletion( long elapsedMillis, ExactFraction rate, IntConsumer reserve )
    {
      // compare the exact completion before narrowing the represented offset to long
      if ( m_remaining.isZero() )
        return new WorkBoundary( 0, false );
      if ( rate.isZero() )
        return null;

      m_remaining.reserveWork( rate, reserve );
      var exact = m_remaining.divide( rate );
      exact.reserveWork( ExactFraction.ONE, reserve );
      BigInteger[] parts = exact.wholeAndRemainder();
      boolean fractional = parts[1].signum() != 0;
      BigInteger offset = fractional ? parts[0].add( BigInteger.ONE ) : parts[0];
      return offset.compareTo( BigInteger.valueOf( elapsedMillis ) ) <= 0
          ? new WorkBoundary( offset.longValueExact(), fractional )
          : null;
    }

    /************************************* prepareInterval ****************************************/
    ExactWorkUpdate prepareInterval( long elapsedMillis, ExactFraction rate, boolean clipped, IntConsumer reserve )
    {
      // prepare the new remainder and final productive fraction before mutating the clock
      rate.reserveWork( ExactFraction.ONE, reserve );
      ExactFraction full = rate.multiply( clipped ? elapsedMillis - 1 : elapsedMillis );
      m_remaining.reserveWork( full, reserve );
      ExactFraction remaining = m_remaining.subtract( full );
      if ( !clipped )
        return new ExactWorkUpdate( remaining, null );

      remaining.reserveWork( rate, reserve );
      return new ExactWorkUpdate( ExactFraction.ZERO, remaining.divide( rate ) );
    }

    /************************************** commitInterval ****************************************/
    void commitInterval( ExactWorkUpdate update )
    {
      // apply a previously admitted interval without further arithmetic
      m_remaining = update.remaining();
    }
  }

  /***************************************** constructor *****************************************/
  private IntervalProgress()
  {
    // keep progression state in the individual work clocks
  }

  /**************************************** toTargetMillis ***************************************/
  // convert entered seconds/hundredths as integers; calculated work never passes through input rounding.
  static long toTargetMillis( TimeSpan target )
  {
    // convert an entered target in seconds, minutes or hours to exact whole-millisecond units
    Objects.requireNonNull( target, "target" );
    int millisPerQuantity = switch ( target.getUnit() )
    {
      case SECONDS -> 1_000;
      case MINUTES -> 600;
      case HOURS -> 36_000;
      default -> throw new IllegalArgumentException( "Target conversion supports seconds, minutes and hours only" );
    };

    // even the maximum hour quantity fits within the exact millisecond range
    return (long) target.getQuantity() * millisPerQuantity;
  }
}
