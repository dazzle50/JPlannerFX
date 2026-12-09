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
import java.util.ArrayList;
import java.util.List;

import javafx.geometry.Insets;
import rjc.jplanner.gui.CollapseBox;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.schedule.ResourceAvailability.Shift;
import rjc.jplanner.plan.schedule.ResourceAvailability.Slot;
import rjc.table.data.TableData;
import rjc.table.data.types.Time;
import rjc.table.view.Colours;
import rjc.table.view.cell.CellVisual;

/*************************************************************************************************/
/********************** Table data for one page of resource availability *************************/
/*************************************************************************************************/

final class ResourceAvailabilityData extends TableData
{
  private static final String[] HEADINGS = { "Resource", "Start", "End", "Working time", "Spare", "Available",
      "Allocated" }; // report column titles

  // visible row containing a summary, a shift, or the action to reveal more shifts
  record Row( Slot slot, Shift shift )
  {
  }

  private final Plan       m_plan;                              // plan used to label resources
  private final CellVisual m_resourceVisual = new CellVisual(); // styling shared by all resource names
  private final CellVisual m_detailVisual   = new CellVisual(); // light grey styling shared by expanded rows
  private List<Row>        m_rows           = List.of();        // visible rows on the current page

  /***************************************** constructor *****************************************/
  ResourceAvailabilityData( Plan plan )
  {
    // configure the seven read-only report columns
    m_plan = plan;
    setColumnCount( HEADINGS.length );
    m_detailVisual.cellBackground = Colours.CELL_DISABLED_BACKGROUND;

    // reserve the same space before the resource name on every summary row
    var insets = m_resourceVisual.textInsets;
    m_resourceVisual.textInsets = new Insets( insets.getTop(), insets.getRight(), insets.getBottom(),
        insets.getLeft() + CollapseBox.CONTROL_WIDTH );
  }

  /****************************************** showPage *******************************************/
  void showPage( List<Slot> slots, Slot expanded, List<Shift> shifts, boolean more )
  {
    // insert the requested detail immediately after its summary on the visible page
    var rows = new ArrayList<Row>( slots.size() + shifts.size() + ( more ? 1 : 0 ) );
    for ( var slot : slots )
    {
      rows.add( new Row( slot, null ) );
      if ( slot == expanded )
      {
        for ( var shift : shifts )
          rows.add( new Row( null, shift ) );
        if ( more )
          rows.add( new Row( null, null ) );
      }
    }

    m_rows = rows;
    setRowCount( rows.size() );
    signalTableChanged();
  }

  /********************************************* row *********************************************/
  Row row( int dataRow )
  {
    // ignore header and empty table positions
    return dataRow >= 0 && dataRow < m_rows.size() ? m_rows.get( dataRow ) : null;
  }

  /****************************************** summaryRow *****************************************/
  int summaryRow( Slot slot )
  {
    // locate the same summary after inserting or removing its detail rows
    for ( int row = 0; row < m_rows.size(); row++ )
      if ( m_rows.get( row ).slot() == slot )
        return row;
    throw new IllegalArgumentException( "Summary is outside the current page" );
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

    var row = m_rows.get( dataRow );
    if ( row.slot() == null )
    {
      var shift = row.shift();
      if ( shift == null )
        return dataColumn == 0 ? "Show more shifts" : null;

      return switch ( dataColumn )
      {
        case 0 -> "    Working period";
        case 1 -> shift.start();
        case 2 -> shift.end();
        case 3 -> duration( shift.end().toSerialMilliseconds() - shift.start().toSerialMilliseconds() );
        default -> null;
      };
    }

    var slot = row.slot();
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

  /****************************************** getVisual ******************************************/
  @Override
  public CellVisual getVisual( int dataColumn, int dataRow )
  {
    // apply resource padding and distinguish expanded details from summary rows
    var row = row( dataRow );
    if ( dataColumn >= 0 && row != null && row.slot() == null )
      return m_detailVisual;
    if ( dataColumn == 0 && row != null )
      return m_resourceVisual;
    return super.getVisual( dataColumn, dataRow );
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
