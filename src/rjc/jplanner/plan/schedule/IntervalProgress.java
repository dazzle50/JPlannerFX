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
/******************* Measures duration and resource work over a supplied interval ****************/
/*************************************************************************************************/

final class IntervalProgress
{
  private static final long MAX_EXACT_MILLIS = 1L << 53; // largest exact whole-millisecond double value

  // work uses resource-milliseconds; entries follow the supplied allocation order.
  static final class Measurement
  {
    private final long     m_durationMillis;     // project working milliseconds
    private final double[] m_resourceWorkMillis; // privately owned resource contributions
    private final double   m_workMillis;         // compensated total of resource contributions

    /*************************************** constructor *****************************************/
    private Measurement( long durationMillis, double[] resourceWorkMillis, double workMillis )
    {
      // retain measured duration, private per-resource credits and their compensated total
      m_durationMillis = durationMillis;
      m_resourceWorkMillis = resourceWorkMillis;
      m_workMillis = workMillis;
    }

    /************************************* getDurationMillis *************************************/
    long getDurationMillis()
    {
      // return measured project-working milliseconds, counted once independently of resource quantity
      return m_durationMillis;
    }

    /************************************** getResourceCount *************************************/
    int getResourceCount()
    {
      // return the number of resource credits in the original allocation order
      return m_resourceWorkMillis.length;
    }

    /*********************************** getResourceWorkMillis ***********************************/
    double getResourceWorkMillis( int index )
    {
      // return the measured resource-millisecond credit at this allocation position
      return m_resourceWorkMillis[index];
    }

    /*************************************** getWorkMillis ***************************************/
    double getWorkMillis()
    {
      // return credited resource-milliseconds without passing calculated work through input rounding
      // defer aggregate overflow until the total is requested; individual resource work remains usable.
      if ( !Double.isFinite( m_workMillis ) )
        throw new ArithmeticException( "Total work exceeds the supported double range" );
      return m_workMillis;
    }
  }

  // completion is an offset from the supplied interval start; work is for the sole resource.
  static final class WorkCompletion
  {
    private final long   m_completionOffsetMillis; // represented completion offset, or -1 when not reached
    private final double m_workMillis;             // credited resource-milliseconds, clipped at completion

    /*************************************** constructor *****************************************/
    private WorkCompletion( long completionMillis, double workMillis )
    {
      // retain the completion offset or -1 together with the credited work for the sole resource
      m_completionOffsetMillis = completionMillis;
      m_workMillis = workMillis;
    }

    /********************************* getCompletionOffsetMillis *********************************/
    long getCompletionOffsetMillis()
    {
      // return the completion offset from interval start, or -1 when the target was not reached
      return m_completionOffsetMillis;
    }

    /*************************************** getWorkMillis ***************************************/
    double getWorkMillis()
    {
      // return credited resource-milliseconds without passing calculated work through input rounding
      return m_workMillis;
    }
  }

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

    /************************************** measureInterval **************************************/
    WorkCompletion measureInterval( long elapsedMillis, long rate100 )
    {
      // credit at most the target while retaining the exact remainder for later intervals
      if ( elapsedMillis < 0 || elapsedMillis > MAX_EXACT_MILLIS )
        throw new IllegalArgumentException( "Elapsed milliseconds must be non-negative and exactly representable" );
      if ( rate100 < 0 )
        throw new IllegalArgumentException( "Allocation must be non-negative" );

      WorkBoundary completion = findCompletion( elapsedMillis, rate100 );
      long credit100 = completion == null ? rate100 * elapsedMillis : m_remainingWork100;
      m_remainingWork100 -= credit100;
      double workMillis = credit100 / 100 + ( credit100 % 100 ) / 100.0;
      return new WorkCompletion( completion == null ? -1 : completion.offsetMillis(), workMillis );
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
      // start with whole resource-milliseconds or hundredths of a resource-day
      m_remaining = ExactFraction.of( target, 1 );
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
    // use static measurements without retaining progress between supplied intervals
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

  /*************************************** measureInterval ***************************************/
  // callers supply [start, end) with unchanged calendar state and allocations after resource restrictions.
  // this measures the whole interval; target clipping and resource-release dates are calculated separately.
  static Measurement measureInterval( long elapsedMillis, boolean projectWorking, double[] allocations )
  {
    // measure duration and per-resource work across the entire supplied interval with constant allocations
    Objects.requireNonNull( allocations, "allocations" );
    if ( elapsedMillis < 0 || elapsedMillis > MAX_EXACT_MILLIS )
      throw new IllegalArgumentException( "Elapsed milliseconds must be non-negative and exactly representable" );

    double[] work = new double[allocations.length];
    double sum = 0.0, correction = 0.0;
    for ( int resource = 0; resource < allocations.length; resource++ )
    {
      double allocation = allocations[resource];
      // validate even empty intervals and project-calendar gaps; resources have independent work clocks.
      if ( !Double.isFinite( allocation ) || allocation < 0.0 )
        throw new IllegalArgumentException( "Allocation must be finite and non-negative" );

      work[resource] = allocation * elapsedMillis;
      if ( !Double.isFinite( work[resource] ) )
        throw new ArithmeticException( "Resource work exceeds the supported double range" );

      // compensate in the calculation loop so small contributions survive without another array scan.
      double contribution = work[resource];
      double next = sum + contribution;
      correction += sum >= contribution ? ( sum - next ) + contribution : ( contribution - next ) + sum;
      sum = next;
    }

    return new Measurement( projectWorking ? elapsedMillis : 0, work, sum + correction );
  }

  /*********************************** measureToDurationTarget ***********************************/
  // targetDurationMillis is the remaining project working duration at the supplied interval start.
  // exact durationMillis equality with that target establishes completion at the same offset, including zero.
  static Measurement measureToDurationTarget( long elapsedMillis, long targetDurationMillis, boolean projectWorking,
      double[] allocations )
  {
    // measure interval progress clipped at the remaining project-working-duration target
    // validate the original interval before clipping so a short target cannot hide an invalid elapsed value.
    if ( elapsedMillis < 0 || elapsedMillis > MAX_EXACT_MILLIS )
      throw new IllegalArgumentException( "Elapsed milliseconds must be non-negative and exactly representable" );
    if ( targetDurationMillis < 0 || targetDurationMillis > MAX_EXACT_MILLIS )
      throw new IllegalArgumentException( "Duration target must be non-negative and exactly representable" );

    // instantaneous tasks receive no work; positive targets allow resource work throughout project-calendar gaps.
    long productiveMillis = elapsedMillis;
    if ( targetDurationMillis == 0 )
      productiveMillis = 0;
    else if ( projectWorking )
      productiveMillis = Math.min( elapsedMillis, targetDurationMillis );

    // calculation validates every allocation even when clipping leaves no productive time.
    return measureInterval( productiveMillis, projectWorking, allocations );
  }

  /************************************* measureToWorkTarget *************************************/
  static WorkCompletion measureToWorkTarget( long elapsedMillis, long targetWorkMillis, long allocation100 )
  {
    // measure one interval against a fresh target using the same boundary and credit rules
    return new WorkTarget( targetWorkMillis ).measureInterval( elapsedMillis, allocation100 );
  }
}
