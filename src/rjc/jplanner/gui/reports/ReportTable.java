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

import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;
import rjc.table.signal.ObservableStatus;
import rjc.table.signal.ObservableStatus.Level;
import rjc.table.view.TableContextMenu;
import rjc.table.view.TableContextMenu.TableMenuItems;
import rjc.table.view.TableView;
import rjc.table.view.axis.TableAxis;
import rjc.table.view.cursor.Cursors;

/*************************************************************************************************/
/*********************** Shared table behaviour and display for plan reports *********************/
/*************************************************************************************************/

final class ReportTable
{
  /***************************************** constructor *****************************************/
  private ReportTable()
  {
    // keep shared report table behaviour static
  }

  /****************************************** configure ******************************************/
  static void configure( TableView table )
  {
    // keep the report's row mapping and column layout when it replaces its data
    TableContextMenu.disable( table, TableMenuItems.COLUMN_HIDE, TableMenuItems.COLUMN_SHOW, TableMenuItems.ROW_SORT,
        TableMenuItems.ROW_FILTER_TEXT );

    // header drags can also reorder view indexes without using the context menu
    table.addEventFilter( MouseEvent.MOUSE_PRESSED, event ->
    {
      var cursor = table.getCursor();
      if ( event.getButton() == MouseButton.PRIMARY
          && ( cursor == Cursors.ROWS_REORDER || cursor == Cursors.COLUMNS_REORDER ) )
        event.consume();
    } );

    table.setStatus( createStatus() );
    table.setFocusTraversable( true );
  }

  /*************************************** clearSelection ****************************************/
  static void clearSelection( TableView table )
  {
    // discard selection positions before the table replaces its row mapping
    table.getSelection().clear();
    table.getFocusCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    table.getSelectCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
  }

  /**************************************** scheduleStatus ***************************************/
  static String scheduleStatus( Plan plan )
  {
    // describe the published result and its freshness for reports that retain stale rows
    String status = switch ( plan.getScheduleOutcome() )
    {
      case NONE -> "No schedule results";
      case COMPLETE -> "Schedule complete";
      case PARTIAL -> "Schedule incomplete";
    };
    return plan.isScheduleOutOfDate() ? "Out of date · " + status : status;
  }

  /**************************************** resourceLabel ****************************************/
  static String resourceLabel( Plan plan, Resource resource )
  {
    // label the special resource and identify named resources by initials and name
    if ( resource == plan.getResource( 0 ) )
      return "Unassigned";

    String initials = resource.getInitials();
    String name = (String) resource.getValue( Resource.FIELD.Name.ordinal() );
    return name == null || name.isBlank() ? initials : initials + " – " + name;
  }

  /***************************************** createStatus *****************************************/
  static ObservableStatus createStatus()
  {
    // cancel the status's initial timer because report controls do not schedule timed messages
    var status = new ObservableStatus( Level.INFO, "" );
    status.clear();
    return status;
  }

  /****************************************** formatDate ******************************************/
  static String formatDate( Plan plan, DateTime time )
  {
    // retain signed years and exact sub-minute boundaries that can otherwise appear identical
    if ( time.getDate().getYear() <= 0 || time.toSerialMilliseconds() % Time.MILLIS_PER_MINUTE != 0 )
      return time.toString();
    return time.format( plan.getDateTimeFormat() );
  }
}
