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

package rjc.jplanner.gui.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.schedule.ResourceAvailability.Slot;
import rjc.table.data.TableData;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/********************** Table data for one page of resource availability *************************/
/*************************************************************************************************/

final class ResourceAvailabilityData extends TableData
{
  private static final String[] HEADINGS = { "Resource", "Start", "End", "Working time", "Spare", "Available",
      "Allocated" };                                                                                          // report column titles

  private final Plan            m_plan;                                                                       // plan used to label resources
  private List<Slot>            m_rows   = List.of();                                                         // summaries on the current page

  /***************************************** constructor *****************************************/
  ResourceAvailabilityData( Plan plan )
  {
    // configure the seven read-only report columns
    m_plan = plan;
    setColumnCount( HEADINGS.length );
  }

  /****************************************** showPage *******************************************/
  void showPage( List<Slot> slots )
  {
    // replace the current page with the supplied summaries
    m_rows = slots;
    setRowCount( slots.size() );
    signalTableChanged();
  }

  /******************************************* getValue ******************************************/
  @Override
  public Object getValue( int dataColumn, int dataRow )
  {
    // return typed dates and quantities so their display formatting stays in the view
    if ( dataColumn == HEADER )
      return dataRow == HEADER ? null : dataRow + 1;
    if ( dataRow == HEADER )
      return HEADINGS[dataColumn];

    var slot = m_rows.get( dataRow );
    return switch ( dataColumn )
    {
      case 0 -> AllocationReportData.resourceLabel( m_plan, slot.resource() );
      case 1 -> slot.start();
      case 2 -> slot.end();
      case 3 -> slot.workingMillis() == null ? null : duration( slot.workingMillis() );
      case 4 -> slot.spare();
      case 5 -> slot.available();
      case 6 -> slot.allocated();
      default -> throw new IllegalArgumentException( "Unrecognised availability column " + dataColumn );
    };
  }

  /******************************************* duration ******************************************/
  private static String duration( long working )
  {
    // use the largest supported unit that represents the working time exactly
    if ( working >= Time.MILLIS_PER_HOUR && working % ( Time.MILLIS_PER_HOUR / 100 ) == 0 )
      return durationText( working, Time.MILLIS_PER_HOUR, 2, "h" );
    if ( working >= Time.MILLIS_PER_MINUTE && working % ( Time.MILLIS_PER_MINUTE / 100 ) == 0 )
      return durationText( working, Time.MILLIS_PER_MINUTE, 2, "min" );
    return durationText( working, Time.MILLIS_PER_SECOND, 3, "s" );
  }

  /**************************************** durationText *****************************************/
  private static String durationText( long working, long unitMillis, int decimals, String unit )
  {
    // show the exact working time without trailing zeroes
    return BigDecimal.valueOf( working ).divide( BigDecimal.valueOf( unitMillis ), decimals, RoundingMode.UNNECESSARY )
        .stripTrailingZeros().toPlainString() + " " + unit;
  }
}
