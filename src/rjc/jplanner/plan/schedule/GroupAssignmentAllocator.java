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

import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;

/*************************************************************************************************/
/****************** Coordinates one task's capped requests across shared resources ***************/
/*************************************************************************************************/

final class GroupAssignmentAllocator
{
  static final long ALL_AVAILABLE = -1; // request all remaining capacity

  // aggregate maximum in ten-thousandths of a unit and the matching resource indexes
  record Request( long maximum10000, int[] members )
  {
  }

  private final List<Request>     m_requests;      // resolved requests for this task
  private final boolean[]         m_allAvailable;  // union of resources claimed all available
  private final int[][]           m_slots;         // each explicit match's position in the resource's offers
  private final ExactFraction[][] m_offers;        // tentative offers by resource, then accepted shares
  private final ExactFraction[]   m_maxima;        // entered explicit maxima with exact decimal precision
  private final ExactFraction[]   m_remainingCaps; // unfilled explicit maxima in this interval
  private final int               m_roundWork;     // resource, request and match visits per round

  /***************************************** constructor *****************************************/
  GroupAssignmentAllocator( int resourceCount, List<Request> requests )
  {
    // index the explicit matches by resource once for use at each allocation boundary
    m_requests = List.copyOf( requests );
    m_allAvailable = new boolean[resourceCount];
    m_slots = new int[requests.size()][];
    m_offers = new ExactFraction[resourceCount][];
    m_maxima = new ExactFraction[requests.size()];
    m_remainingCaps = new ExactFraction[requests.size()];

    int[] counts = new int[resourceCount];
    int matches = 0;
    for ( int index = 0; index < requests.size(); index++ )
    {
      Request request = requests.get( index );
      if ( request.maximum10000() == ALL_AVAILABLE )
      {
        m_maxima[index] = ExactFraction.ZERO;
        for ( int member : request.members() )
          m_allAvailable[member] = true;
      }
      else
      {
        m_maxima[index] = ExactFraction.of( request.maximum10000(), 10_000 );
        int[] members = request.members();
        matches += members.length;
        m_slots[index] = new int[members.length];
        for ( int match = 0; match < members.length; match++ )
          m_slots[index][match] = counts[members[match]]++;
      }
    }
    for ( int resource = 0; resource < counts.length; resource++ )
      m_offers[resource] = new ExactFraction[counts[resource]];
    m_roundWork = matches + resourceCount + requests.size();
  }

  /***************************************** constructor *****************************************/
  GroupAssignmentAllocator( GroupAssignmentAllocator source )
  {
    // reuse the resolved inputs while giving a lead trial its own working balances
    this( source.m_offers.length, source.m_requests );
  }

  /***************************************** allocateExact ***************************************/
  ExactFraction[] allocateExact( ExactFraction[] available, IntConsumer reserveWork )
  {
    // work against a private capacity copy and apply all-available coverage before explicit caps
    ExactFraction[] remaining = available.clone();
    for ( int resource = 0; resource < remaining.length; resource++ )
      if ( m_allAvailable[resource] )
        remaining[resource] = ExactFraction.ZERO;
    System.arraycopy( m_maxima, 0, m_remainingCaps, 0, m_maxima.length );

    // each round satisfies an assignment or exhausts a resource, without moving settled grants
    while ( true )
    {
      reserveWork.accept( m_roundWork );
      if ( !makeOffers( remaining, reserveWork ) )
        break;

      for ( int resource = 0; resource < remaining.length; resource++ )
        if ( !remaining[resource].isZero() && m_offers[resource].length > 0 )
          limitOffers( m_offers[resource], remaining[resource], reserveWork );

      // commit each accepted offer against the same round's request and capacity balances
      for ( int request = 0; request < m_requests.size(); request++ )
        if ( !m_remainingCaps[request].isZero() )
        {
          int[] members = m_requests.get( request ).members();
          int[] slots = m_slots[request];
          for ( int match = 0; match < members.length; match++ )
          {
            int member = members[match];
            ExactFraction grant = m_offers[member][slots[match]];
            if ( !grant.isZero() )
            {
              m_remainingCaps[request].reserveWork( grant, reserveWork );
              remaining[member].reserveWork( grant, reserveWork );
              m_remainingCaps[request] = m_remainingCaps[request].subtract( grant );
              remaining[member] = remaining[member].subtract( grant );
            }
          }
        }
    }

    for ( int resource = 0; resource < remaining.length; resource++ )
    {
      available[resource].reserveWork( remaining[resource], reserveWork );
      remaining[resource] = available[resource].subtract( remaining[resource] );
    }
    return remaining;
  }

  /****************************************** makeOffers *****************************************/
  private boolean makeOffers( ExactFraction[] remaining, IntConsumer reserveWork )
  {
    // offer an equal part of each unsatisfied maximum to every available member
    for ( ExactFraction[] offers : m_offers )
      Arrays.fill( offers, ExactFraction.ZERO );
    boolean hasOffers = false;
    for ( int request = 0; request < m_requests.size(); request++ )
      if ( !m_remainingCaps[request].isZero() )
      {
        int[] members = m_requests.get( request ).members();
        int count = 0;
        for ( int resource : members )
          if ( !remaining[resource].isZero() )
            count++;
        if ( count == 0 )
          continue;

        m_remainingCaps[request].reserveWork( ExactFraction.ONE, reserveWork );
        ExactFraction share = m_remainingCaps[request].divide( count );
        int[] slots = m_slots[request];
        for ( int match = 0; match < members.length; match++ )
          if ( !remaining[members[match]].isZero() )
            m_offers[members[match]][slots[match]] = share;
        hasOffers = true;
      }
    return hasOffers;
  }

  /****************************************** limitOffers ****************************************/
  private void limitOffers( ExactFraction[] offers, ExactFraction capacity, IntConsumer reserveWork )
  {
    // satisfy smaller offers first and split the remaining capacity among larger offers
    ExactFraction[] sorted = offers.clone();
    Arrays.sort( sorted, ( first, second ) ->
    {
      first.reserveWork( second, reserveWork );
      return first.compareTo( second );
    } );
    for ( int index = 0; index < sorted.length; index++ )
    {
      if ( sorted[index].isZero() )
        continue;

      capacity.reserveWork( ExactFraction.ONE, reserveWork );
      ExactFraction share = capacity.divide( sorted.length - index );
      sorted[index].reserveWork( share, reserveWork );
      if ( sorted[index].compareTo( share ) <= 0 )
      {
        capacity = capacity.subtract( sorted[index] );
        continue;
      }

      for ( int offer = 0; offer < offers.length; offer++ )
      {
        offers[offer].reserveWork( share, reserveWork );
        offers[offer] = offers[offer].min( share );
      }
      return;
    }
  }
}
