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

import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.gui.tasks.TasksData;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Task.FIELD;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.table.data.types.DateTime;
import rjc.table.undo.IUndoCommand;

/*************************************************************************************************/
/*********************** Undo command for a task type and its fixed inputs ***********************/
/*************************************************************************************************/

public final class CommandTaskSetType implements IUndoCommand
{
  private final TasksData  m_data;      // task table to update and notify
  private final Plan       m_plan;      // owning plan whose results are discarded on replay
  private final int        m_dataRow;   // original model position
  private final Task       m_task;      // same task object throughout history
  private final TypeInputs m_oldInputs; // type and fixed dates before conversion
  private final TypeInputs m_newInputs; // type and fixed dates adopted by the initial conversion

  // only the dates fixed by this type belong in input history
  private record TypeInputs( TaskType type, DateTime start, DateTime end )
  {
  }

  /**************************************** constructor ******************************************/
  public CommandTaskSetType( TasksData data, int dataRow, TaskType type )
  {
    // convert once and capture the fixed inputs on either side for history
    if ( data == null )
      throw new IllegalArgumentException( "Task data must not be null" );

    // retain the table's validation, including its protection of summary tasks
    String problem = data.testValue( FIELD.Type.ordinal(), dataRow, type );
    if ( problem != null )
      throw new IllegalArgumentException( problem );

    m_data = data;
    m_dataRow = dataRow;
    m_plan = ( (PlanContext) data.getUserData() ).getPlan();
    m_task = m_plan.getTask( dataRow );
    m_oldInputs = captureInputs();
    if ( m_oldInputs.type() == type )
    {
      m_newInputs = m_oldInputs;
      return;
    }

    // let the initial conversion adopt dates that become fixed before it discards any schedule
    problem = m_data.setValue( FIELD.Type.ordinal(), m_dataRow, type );
    if ( problem != null )
      throw new IllegalArgumentException( problem );
    m_newInputs = captureInputs();
  }

  /**************************************** captureInputs ****************************************/
  private TypeInputs captureInputs()
  {
    // capture exact entered dates, including missing values and stored midnight notation
    TaskType type = m_task.getTaskType();
    TaskTiming timing = m_task.getTiming();
    DateTime start = type.hasFixedStart() ? timing.getStart() : null;
    DateTime end = type.hasFixedEnd() ? timing.getEnd() : null;
    return new TypeInputs( type, start, end );
  }

  /******************************************* apply *********************************************/
  private void apply( TypeInputs inputs )
  {
    // restore a saved type and its fixed dates, then discard calculated results before notifying views
    if ( !isValid() )
      return;

    // linear history restores model positions before replay; never update another row's task
    if ( m_dataRow >= m_plan.getTasks().size() || m_plan.getTask( m_dataRow ) != m_task )
      throw new IllegalStateException( "Task type history no longer matches the plan" );

    // install only inputs so replay cannot re-adopt dates produced by a later schedule
    m_task.restoreTypeAndTiming( inputs.type(), new TaskTiming( inputs.start(), inputs.end(), null, null, null ) );
    if ( m_plan.getScheduleOutcome() != Plan.ScheduleOutcome.NONE )
      m_plan.resetCalculatedResults();
    else
      m_task.resetCalculatedResults( false );

    m_plan.scheduleInputsChanged();
    m_data.signalRowChanged( m_dataRow );
  }

  /******************************************* redo **********************************************/
  @Override
  public void redo()
  {
    // restore the type and fixed dates adopted by the initial conversion
    apply( m_newInputs );
  }

  /******************************************* undo **********************************************/
  @Override
  public void undo()
  {
    // restore the original type and its fixed dates
    apply( m_oldInputs );
  }

  /******************************************* isValid *******************************************/
  @Override
  public boolean isValid()
  {
    // add only genuine type changes to history
    return m_oldInputs.type() != m_newInputs.type();
  }

  /******************************************** text *********************************************/
  @Override
  public String text()
  {
    // describe the conversion recorded in history
    return "Task " + m_dataRow + " type = " + m_newInputs.type();
  }
}
