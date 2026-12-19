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

package rjc.jplanner.gui;

import java.util.prefs.Preferences;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.TextInputControl;
import rjc.jplanner.gui.calendars.CalendarsData;
import rjc.jplanner.gui.days.DaysData;
import rjc.jplanner.gui.resources.ResourcesData;
import rjc.jplanner.gui.tasks.TasksData;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.schedule.Schedule;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.storage.PlanLoadResult;
import rjc.table.signal.ObservableStatus;
import rjc.table.signal.ObservableStatus.Level;
import rjc.table.undo.UndoStack;
import rjc.table.view.editor.AbstractCellEditor;

/*************************************************************************************************/
/************** Container for Plan, Status, UndoStack, and TableView data sources  ***************/
/*************************************************************************************************/

/**
 * Structure holding Plan, Status, UndoStack, and TableView data sources.
 * Acts as the central data provider for the JPlannerFX GUI components.
 */
public class PlanContext
{
  private static final String                         AUTOMATIC_SCHEDULING     = "automaticScheduling";         // application preference key

  private final ReadOnlyBooleanWrapper                m_clearScheduleAvailable = new ReadOnlyBooleanWrapper();  // pending or retained schedule

  // automatic scheduling state
  private final Preferences                           m_preferences            = Preferences
      .userNodeForPackage( PlanContext.class );                                                                 // application settings
  private boolean                                     m_automaticScheduling    = m_preferences
      .getBoolean( AUTOMATIC_SCHEDULING, false );                                                               // toggle state
  private boolean                                     m_schedulePending;                                        // active plan has requested a run
  private boolean                                     m_scheduleCallbackQueued;                                 // a JavaFX callback is already queued
  private long                                        m_seenScheduleInputRevision;                              // scheduling inputs observed at the last edit boundary

  // context main components
  private Plan                                        m_plan;
  private final ObservableStatus                      m_status;
  private final UndoStack                             m_undoStack;
  private final MainWindow                            m_gui;

  // data wrappers for TableView data sources
  private DaysData                                    m_dayData;
  private CalendarsData                               m_calendarData;
  private ResourcesData                               m_resourceData;
  private TasksData                                   m_taskData;
  private long                                        m_savedScheduleRevision;                                  // result revision captured by load or successful save
  private long                                        m_shownScheduleRevision;                                  // last result revision shown in the views

  private final ReadOnlyObjectWrapper<PlanLoadResult> m_recoveryReport         = new ReadOnlyObjectWrapper<>(); // active plan report
  private boolean                                     m_needsRecoveredCopy;                                     // first save of repaired data is pending

  /**************************************** constructor ******************************************/
  public PlanContext( MainWindow gui )
  {
    // prepare context contents
    m_status = new ObservableStatus();
    m_undoStack = new UndoStack();
    m_undoStack.addListener( ( sender, message ) ->
    {
      if ( m_plan != null && m_plan.getScheduleRevision() != m_shownScheduleRevision )
      {
        refreshTaskSchedule();
        gui.refreshPlanDetails();
      }
      else if ( m_plan != null )
        gui.refreshReportInputs();

      if ( m_plan != null && m_seenScheduleInputRevision != m_plan.getScheduleInputRevision() )
      {
        m_seenScheduleInputRevision = m_plan.getScheduleInputRevision();
        if ( m_automaticScheduling )
          requestSchedule();
      }
    } );
    m_gui = gui;

    var plan = new Plan();
    plan.initialise();
    replacePlan( plan );
  }

  /**************************************** replacePlan ******************************************/
  public void replacePlan( Plan newPlan )
  {
    // install a plan with no file recovery state
    replacePlan( newPlan, null );
  }

  /*************************************** replaceLoadedPlan *************************************/
  void replaceLoadedPlan( PlanLoadResult result )
  {
    // install the loaded plan and its provenance together
    replacePlan( result.plan(), result );
  }

  /**************************************** replacePlan ******************************************/
  private void replacePlan( Plan newPlan, PlanLoadResult result )
  {
    // rebuild TableView data sources using plan sub-collections
    m_schedulePending = false;
    m_plan = newPlan;
    refreshClearScheduleAvailability();
    m_seenScheduleInputRevision = newPlan.getScheduleInputRevision();
    m_needsRecoveredCopy = result != null && result.changedSavedData();
    m_savedScheduleRevision = newPlan.getScheduleRevision();
    m_shownScheduleRevision = m_savedScheduleRevision;
    m_dayData = new DaysData( m_plan.getDayTypes() );
    m_calendarData = new CalendarsData( m_plan.getCalendars() );
    m_resourceData = new ResourcesData( m_plan.getResources() );
    m_taskData = new TasksData( m_plan.getTasks() );

    // set user-data for tables to allow them to access this context
    m_dayData.setUserData( this );
    m_calendarData.setUserData( this );
    m_resourceData.setUserData( this );
    m_taskData.setUserData( this );

    // previous undo history and status no longer apply to the new plan
    m_recoveryReport.set( result == null || result.diagnostics().isEmpty() ? null : result );
    m_undoStack.clear();
    m_status.clear();
    m_gui.rebuildTabs();
  }

  /******************************************* isClean *******************************************/
  public boolean isClean()
  {
    // check the recovered-copy state, input history and the saved schedule revision
    return !m_needsRecoveredCopy && m_undoStack.isClean() && m_savedScheduleRevision == m_plan.getScheduleRevision();
  }

  /****************************************** markSaved ******************************************/
  public void markSaved()
  {
    // record the saved baseline for input history and retained schedule results
    m_needsRecoveredCopy = false;
    m_savedScheduleRevision = m_plan.getScheduleRevision();
    m_undoStack.setClean();
  }

  /************************************* needsRecoveredCopy **************************************/
  boolean needsRecoveredCopy()
  {
    // tell file actions when the first save needs a destination
    return m_needsRecoveredCopy;
  }

  /************************************* recoveryReportProperty **********************************/
  public ReadOnlyObjectProperty<PlanLoadResult> recoveryReportProperty()
  {
    // expose the report for the active plan without allowing callers to replace it
    return m_recoveryReport.getReadOnlyProperty();
  }

  /************************************ isAutomaticScheduling ************************************/
  public boolean isAutomaticScheduling()
  {
    // report the setting to the Edit menu
    return m_automaticScheduling;
  }

  /*********************************** setAutomaticScheduling ************************************/
  public void setAutomaticScheduling( boolean enabled )
  {
    // persist the setting and apply it to the current plan
    if ( m_automaticScheduling == enabled )
      return;

    m_automaticScheduling = enabled;
    m_preferences.putBoolean( AUTOMATIC_SCHEDULING, enabled );
    if ( !enabled )
    {
      m_schedulePending = false;
      refreshClearScheduleAvailability();
    }
    else if ( m_plan.getScheduleOutcome() == ScheduleOutcome.NONE || m_plan.isScheduleOutOfDate() )
      requestSchedule();
  }

  /*************************************** requestSchedule ***************************************/
  private void requestSchedule()
  {
    // use one callback for all requests made before JavaFX services the queue
    m_schedulePending = true;
    refreshClearScheduleAvailability();
    if ( m_scheduleCallbackQueued )
      return;

    m_scheduleCallbackQueued = true;
    Platform.runLater( () ->
    {
      m_scheduleCallbackQueued = false;
      applyPendingSchedule();
    } );
  }

  /************************************ applyPendingSchedule *************************************/
  void applyPendingSchedule()
  {
    // run only if a request still applies to the active plan
    if ( m_schedulePending )
      applySchedule( true );
  }

  /********************************* clearScheduleAvailableProperty *******************************/
  public ReadOnlyBooleanProperty clearScheduleAvailableProperty()
  {
    // expose whether Clear Schedule can cancel a run or discard results
    return m_clearScheduleAvailable.getReadOnlyProperty();
  }

  /********************************* refreshClearScheduleAvailability *****************************/
  private void refreshClearScheduleAvailability()
  {
    // keep the menu usable while a queued run is waiting for JavaFX
    m_clearScheduleAvailable.set( m_schedulePending || m_plan.hasCalculatedResults() );
  }

  /**************************************** clearSchedule ****************************************/
  public void clearSchedule()
  {
    // cancel any run queued while committing edits before discarding the retained result
    m_schedulePending = false;
    if ( !m_plan.hasCalculatedResults() )
    {
      m_clearScheduleAvailable.set( false );
      return;
    }

    m_plan.resetCalculatedResults();
    refreshScheduleResults();
    m_status.update( Level.INFO, "Schedule cleared" );
  }

  /**************************************** applySchedule ****************************************/
  public void applySchedule()
  {
    // run the explicit Schedule command after the caller has committed the editor
    applySchedule( false );
  }

  /**************************************** applySchedule ****************************************/
  private void applySchedule( boolean automatic )
  {
    // consume any pending request and keep an active editor's validation status intact
    m_schedulePending = false;
    Plan plan = m_plan;
    m_seenScheduleInputRevision = plan.getScheduleInputRevision();
    var focus = m_gui.getFocusOwner();
    boolean reportStatus = !automatic
        || !( focus instanceof TextInputControl || AbstractCellEditor.isEditorNode( focus ) );
    long revision = plan.getScheduleRevision();
    try
    {
      Schedule.apply( plan );
    }
    catch ( RuntimeException failure )
    {
      String rejection = plan.getSchedulePreflightFailure();
      if ( plan.getScheduleRevision() != revision )
        refreshScheduleResults();
      else
      {
        refreshClearScheduleAvailability();
        m_gui.refreshSchedulePreflightFailure();
      }
      String message = rejection == null ? TaskTiming.statusSummary( plan.getScheduleReason() )
          : "Scheduling could not start. " + TaskTiming.statusSummary( rejection );
      if ( reportStatus )
        m_status.update( Level.ERROR, message );
      return;
    }

    refreshScheduleResults();
    if ( !reportStatus )
      return;

    if ( plan.getScheduleOutcome() == ScheduleOutcome.COMPLETE )
      m_status.update( Level.INFO, "Schedule complete" );
    else
      m_status.update( Level.WARNING, "Schedule incomplete." );
  }

  /************************************* refreshScheduleResults **********************************/
  public void refreshScheduleResults()
  {
    // refresh calculated fields after a scheduling command
    refreshTaskSchedule();
    m_gui.refreshScheduleDetails();
  }

  /************************************** refreshTaskSchedule ************************************/
  private void refreshTaskSchedule()
  {
    // refresh task results and record the revision shown in the views
    m_shownScheduleRevision = m_plan.getScheduleRevision();
    m_taskData.signalTableChanged();
    refreshClearScheduleAvailability();
  }

  /******************************************* getters *******************************************/
  public Plan getPlan()
  {
    return m_plan;
  }

  public ObservableStatus getStatus()
  {
    return m_status;
  }

  public UndoStack getUndoStack()
  {
    return m_undoStack;
  }

  public MainWindow getGui()
  {
    return m_gui;
  }

  public DaysData getDaysTableData()
  {
    return m_dayData;
  }

  public CalendarsData getCalendarsTableData()
  {
    return m_calendarData;
  }

  public ResourcesData getResourcesTableData()
  {
    return m_resourceData;
  }

  public TasksData getTasksTableData()
  {
    return m_taskData;
  }
}
