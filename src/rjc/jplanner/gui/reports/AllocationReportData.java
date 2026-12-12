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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.schedule.AllocationStore;
import rjc.jplanner.plan.schedule.AllocationStore.Selection;
import rjc.jplanner.plan.tasks.Task;
import rjc.table.data.TableData;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/********************* Read-only table data for retained allocation intervals ********************/
/*************************************************************************************************/

final class AllocationReportData extends TableData
{
  private static final String[]    HEADINGS      = { "Resource", "Task", "Start", "End", "Quantity", "Work (hours)",
      "Work (days)" };                                                                                              // report column titles

  private final Plan               m_plan;                                                                          // plan whose allocation results are
                                                                                                                    // displayed
  private final List<Selection>    m_groups      = new ArrayList<>();                                               // non-empty resource slices in plan order
  private final Map<Task, Integer> m_taskNumbers = new IdentityHashMap<>();                                         // current task numbers by task identity
  private AllocationStore          m_store;                                                                         // allocation store backing the report rows
  private int[]                    m_groupStarts;                                                                   // first report row of each resource slice
  private Selection                m_filtered;                                                                      // selected resource slice, or null for all
                                                                                                                    // resources

  /***************************************** constructor *****************************************/
  AllocationReportData( Plan plan )
  {
    // configure the table columns for the plan's allocation results
    m_plan = plan;
    setColumnCount( HEADINGS.length );
  }

  /******************************************** refresh ******************************************/
  void refresh( Resource resource )
  {
    // install the latest result and apply the resource filter before notifying the table
    var store = m_plan.getAllocations();
    if ( store != m_store )
    {
      m_store = store;
      m_groups.clear();
      m_groupStarts = new int[store.getResourceParticipantCount()];

      // reuse the time-ordered resource slices, keeping only one offset per non-empty slice
      int start = 0;
      for ( int index = 0; index < store.getResourceParticipantCount(); index++ )
      {
        var rows = store.getAllocations( store.getResourceParticipant( index ) );
        if ( rows.size() == 0 )
          continue;

        m_groupStarts[m_groups.size()] = start;
        m_groups.add( rows );
        start += rows.size();
      }
    }

    m_taskNumbers.clear();
    var tasks = m_plan.getTasks();
    for ( int number = 0; number < tasks.size(); number++ )
      m_taskNumbers.put( tasks.get( number ), number );

    m_filtered = resource == null ? null : store.getAllocations( resource );
    setRowCount( m_filtered == null ? store.size() : m_filtered.size() );
    signalTableChanged();
  }

  /******************************************* getValue ******************************************/
  @Override
  public Object getValue( int dataColumn, int dataRow )
  {
    // show the stored bounds and measured credits once per row, including rows spanning calendar breaks
    if ( dataColumn == HEADER )
      return dataRow == HEADER ? null : dataRow + 1;
    if ( dataRow == HEADER )
      return HEADINGS[dataColumn];

    int row = getStoreRow( dataRow );
    return switch ( dataColumn )
    {
      case 0 -> resourceLabel( m_plan, m_store.getResource( row ) );
      case 1 -> taskLabel( m_store.getTask( row ) );
      case 2 -> DateTime.ofSerialMilliseconds( m_store.getStartMillis( row ) );
      case 3 -> DateTime.ofSerialMilliseconds( m_store.getEndMillis( row ) );
      case 4 -> m_store.getQuantity( row );
      case 5 -> m_store.getWorkMillis( row ) / Time.MILLIS_PER_HOUR;
      case 6 -> m_store.getWorkDays( row );
      default -> throw new IllegalArgumentException( "Unrecognised allocation column " + dataColumn );
    };
  }

  /***************************************** getStoreRow *****************************************/
  private int getStoreRow( int row )
  {
    // find the resource slice that contains the display row
    if ( m_filtered != null )
      return m_filtered.getRowIndex( row );

    int group = Arrays.binarySearch( m_groupStarts, 0, m_groups.size(), row );
    if ( group < 0 )
      group = -group - 2;
    return m_groups.get( group ).getRowIndex( row - m_groupStarts[group] );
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

  /****************************************** taskLabel ******************************************/
  private String taskLabel( Task task )
  {
    // show the current plan task number beside the title
    Integer number = m_taskNumbers.get( task );
    String title = (String) task.getValue( Task.FIELD.Title.ordinal() );
    if ( number == null )
      return title;
    return title == null || title.isBlank() ? number.toString() : number + " – " + title;
  }
}
