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

package rjc.jplanner.commands;

import java.util.ArrayList;
import java.util.List;

import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.gui.tasks.TasksData;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.table.data.types.DateTime;
import rjc.table.undo.IUndoCommand;

/*************************************************************************************************/
/******************** Undo command for changing selected task outline levels *********************/
/*************************************************************************************************/

public final class CommandTasksIndent implements IUndoCommand
{
  private final TasksData        m_data;        // task table data to update and notify
  private final Tasks            m_tasks;       // task collection captured from the original plan context
  private final int[]            m_dataRows;    // changed model indexes, not visible row indexes
  private final int[]            m_oldIndents;  // original levels matching the changed indexes
  private final int              m_direction;   // one level inward (+1) or outward (-1)
  private final List<RoleChange> m_roleChanges; // role-changing task identities and ordinary fixed inputs
  private boolean                m_valid;       // initial execution succeeded and changed levels

  // only the ordinary side of a role change can have fixed input dates
  private record RoleChange( int row, Task task, boolean wasSummary, DateTime start, DateTime end )
  {
  }

  /**************************************** constructor ******************************************/
  public CommandTasksIndent( TasksData data, int[] dataRows, int direction )
  {
    // change indentation while retaining the original levels and fixed inputs for undo
    if ( data == null )
      throw new IllegalArgumentException( "Task data must not be null" );
    m_data = data;
    m_tasks = ( (PlanContext) data.getUserData() ).getPlan().getTasks();
    m_direction = direction;

    // validation errors propagate before mutation so the caller can report the conflict
    int[] proposal = m_tasks.proposedIndents( dataRows, direction );
    int count = 0;
    for ( int row = 0; row < proposal.length; row++ )
      if ( proposal[row] != m_tasks.get( row ).getIndent() )
        count++;

    // retain only changed indexes and original levels; full proposals remain temporary
    m_dataRows = new int[count];
    m_oldIndents = new int[count];
    int index = 0;
    for ( int row = 0; row < proposal.length; row++ )
      if ( proposal[row] != m_tasks.get( row ).getIndent() )
      {
        m_dataRows[index] = row;
        m_oldIndents[index++] = m_tasks.get( row ).getIndent();
      }

    m_roleChanges = count == 0 ? List.of() : captureRoleChanges( proposal );
    apply( true );
    m_valid = count > 0;
  }

  /************************************** captureRoleChanges *************************************/
  private List<RoleChange> captureRoleChanges( int[] proposal )
  {
    // compare both outlines because even an unselected parent can gain or lose its children
    var current = m_tasks.buildHierarchy();
    var proposed = m_tasks.buildHierarchy( proposal );
    var changes = new ArrayList<RoleChange>();

    for ( int row = 1; row < proposal.length; row++ )
    {
      boolean wasSummary = current.hasChildren( row );
      if ( wasSummary == proposed.hasChildren( row ) )
        continue;

      Task task = m_tasks.get( row );
      var type = task.getTaskType();
      var timing = task.getTiming();
      DateTime start = !wasSummary && type.hasFixedStart() ? timing.getStart() : null;
      DateTime end = !wasSummary && type.hasFixedEnd() ? timing.getEnd() : null;
      changes.add( new RoleChange( row, task, wasSummary, start, end ) );
    }
    return List.copyOf( changes );
  }

  /******************************************* apply *********************************************/
  private void apply( boolean forward )
  {
    // apply the indent change to the selected tasks and their descendants, either forward or backward
    if ( m_dataRows.length == 0 )
      return;

    // linear history restores model positions before replay; untracked reordering is unsupported
    for ( int row : m_dataRows )
      if ( row <= 0 || row >= m_tasks.size() )
        throw new IllegalStateException( "Task history row no longer exists: " + row );
    for ( RoleChange change : m_roleChanges )
      if ( change.row() >= m_tasks.size() || m_tasks.get( change.row() ) != change.task() )
        throw new IllegalStateException( "Outline history no longer matches task at row " + change.row() );

    int[] proposal = new int[m_tasks.size()];
    for ( int row = 0; row < proposal.length; row++ )
      proposal[row] = m_tasks.get( row ).getIndent();

    // restore exact saved targets, not an inverse action that could include newly acquired children
    for ( int index = 0; index < m_dataRows.length; index++ )
      proposal[m_dataRows[index]] = m_oldIndents[index] + ( forward ? m_direction : 0 );

    m_tasks.setIndents( proposal );

    // restore only fixed inputs for the destination role before observers see the new outline
    for ( RoleChange change : m_roleChanges )
    {
      boolean summary = forward ? !change.wasSummary() : change.wasSummary();
      change.task().restoreOutlineInputs( summary, change.start(), change.end() );
    }
    m_data.signalTableChanged();
  }

  /******************************************* undo **********************************************/
  @Override
  public void undo()
  {
    apply( false );
  }

  /******************************************* redo **********************************************/
  @Override
  public void redo()
  {
    apply( true );
  }

  /******************************************* isValid *******************************************/
  @Override
  public boolean isValid()
  {
    return m_valid;
  }

  /******************************************** text *********************************************/
  @Override
  public String text()
  {
    return m_direction == 1 ? "Indent tasks" : "Outdent tasks";
  }
}
