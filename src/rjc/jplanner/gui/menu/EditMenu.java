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

package rjc.jplanner.gui.menu;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyCombination.Modifier;
import javafx.scene.input.KeyEvent;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.schedule.Schedule;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.table.signal.ObservableStatus.Level;
import rjc.table.undo.UndoStack;

/*************************************************************************************************/
/**************************** Edit menu for main application menu bar ****************************/
/*************************************************************************************************/

public class EditMenu extends Menu
{
  private MenuItem        m_editUndo;
  private MenuItem        m_editRedo;
  private PlanContext     m_context;
  private UndoStack       m_undostack;

  private static Modifier CONTROL = KeyCombination.CONTROL_DOWN;

  /***************************************** constructor *****************************************/
  public EditMenu( PlanContext context )
  {
    // construct edit menu for main window menu bar
    setText( "Edit" );
    m_context = context;
    m_undostack = context.getUndoStack();

    getItems().add( undo() );
    getItems().add( redo() );
    getItems().add( new SeparatorMenuItem() );
    getItems().add( schedule() );
    var clearScheduleItem = new MenuItem( "Clear Schedule" );
    clearScheduleItem.setDisable( true );
    clearScheduleItem.setOnAction( event ->
    {
      clearSchedule();
      clearScheduleItem.setDisable( true );
    } );
    getItems().add( clearScheduleItem );
    getItems().add( findReplace() );

    // refresh command availability when the Edit menu opens
    setOnShowing( event ->
    {
      // check if possible to undo
      boolean undo = m_undostack.getIndex() > 0;
      m_editUndo.setText( "Undo " + ( undo ? m_undostack.getUndoText() : "" ) );
      m_editUndo.setDisable( !undo );

      // check if possible to redo
      boolean redo = m_undostack.getIndex() < m_undostack.getSize();
      m_editRedo.setText( "Redo " + ( redo ? m_undostack.getRedoText() : "" ) );
      m_editRedo.setDisable( !redo );

      clearScheduleItem.setDisable( !m_context.getPlan().hasCalculatedResults() );
    } );
  }

  /******************************************** undo *********************************************/
  private MenuItem undo()
  {
    // undo last command on undo-stack
    m_editUndo = new MenuItem();
    m_editUndo.setAccelerator( new KeyCodeCombination( KeyCode.Z, CONTROL ) );
    m_editUndo.setOnAction( event -> m_undostack.undo() );
    return m_editUndo;
  }

  /******************************************** redo *********************************************/
  private MenuItem redo()
  {
    // redo next command on undo-stack
    m_editRedo = new MenuItem();
    m_editRedo.setAccelerator( new KeyCodeCombination( KeyCode.Y, CONTROL ) );
    m_editRedo.setOnAction( event -> m_undostack.redo() );

    return m_editRedo;
  }

  /***************************************** findReplace *****************************************/
  private MenuItem findReplace()
  {
    // find replace functionality
    MenuItem editFind = new MenuItem( "Find/Replace..." );
    editFind.setAccelerator( new KeyCodeCombination( KeyCode.F, CONTROL ) );
    editFind.setDisable( true );
    return editFind;
  }

  /****************************************** schedule *******************************************/
  private MenuItem schedule()
  {
    // trigger plan scheduling
    MenuItem editSchedule = new MenuItem( "Schedule" );
    var shortcut = new KeyCodeCombination( KeyCode.F9 );
    editSchedule.setAccelerator( shortcut );
    editSchedule.setOnAction( event -> applySchedule() );

    // table views consume key presses before the menu accelerator gets them
    m_context.getGui().addEventFilter( KeyEvent.KEY_PRESSED, event ->
    {
      if ( shortcut.match( event ) )
      {
        event.consume();
        editSchedule.fire();
      }
    } );
    return editSchedule;
  }

  /**************************************** clearSchedule ****************************************/
  private void clearSchedule()
  {
    // discard retained results after committing edits, which can already have cleared them
    m_context.getGui().finishEditing();
    Plan plan = m_context.getPlan();
    if ( !plan.hasCalculatedResults() )
      return;

    plan.resetCalculatedResults();
    m_context.refreshScheduleResults();
    m_context.getStatus().update( Level.INFO, "Schedule cleared" );
  }

  /**************************************** applySchedule ****************************************/
  private void applySchedule()
  {
    // finish active edits, run scheduling and report its outcome
    m_context.getGui().finishEditing();
    Plan plan = m_context.getPlan();
    long revision = plan.getScheduleRevision();
    try
    {
      Schedule.apply( plan );
    }
    catch ( RuntimeException failure )
    {
      String rejection = plan.getSchedulePreflightFailure();
      if ( plan.getScheduleRevision() != revision )
        m_context.refreshScheduleResults();
      else
        m_context.getGui().refreshSchedulePreflightFailure();
      String message = rejection == null ? TaskTiming.statusSummary( plan.getScheduleReason() )
          : "Scheduling could not start. " + TaskTiming.statusSummary( rejection );
      m_context.getStatus().update( Level.ERROR, message );
      return;
    }

    m_context.refreshScheduleResults();
    if ( plan.getScheduleOutcome() == ScheduleOutcome.COMPLETE )
      m_context.getStatus().update( Level.INFO, "Schedule complete" );
    else
      m_context.getStatus().update( Level.WARNING, "Schedule incomplete." );
  }
}
