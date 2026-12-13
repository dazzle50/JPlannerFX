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

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import rjc.jplanner.gui.calendars.CalendarsData;
import rjc.jplanner.gui.days.DaysData;
import rjc.jplanner.gui.resources.ResourcesData;
import rjc.jplanner.gui.tasks.TasksData;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.storage.PlanLoadResult;
import rjc.table.signal.ObservableStatus;
import rjc.table.undo.UndoStack;

/*************************************************************************************************/
/************** Container for Plan, Status, UndoStack, and TableView data sources  ***************/
/*************************************************************************************************/

/**
 * Structure holding Plan, Status, UndoStack, and TableView data sources.
 * Acts as the central data provider for the JPlannerFX GUI components.
 */
public class PlanContext
{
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
  private long                                        m_savedScheduleRevision;                          // result revision captured by load or successful save
  private long                                        m_shownScheduleRevision;                          // last result revision shown in the views

  private final ReadOnlyObjectWrapper<PlanLoadResult> m_recoveryReport = new ReadOnlyObjectWrapper<>(); // active plan report
  private boolean                                     m_needsRecoveredCopy;                             // first save of repaired data is pending

  /**************************************** constructor ******************************************/
  public PlanContext( MainWindow gui )
  {
    // prepare context contents
    m_status = new ObservableStatus();
    m_undoStack = new UndoStack();
    m_undoStack.addListener( ( sender, message ) ->
    {
      if ( m_plan != null && m_plan.getScheduleRevision() != m_shownScheduleRevision )
        refreshScheduleResults();
      else if ( m_plan != null )
        gui.refreshReportInputs();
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
    m_plan = newPlan;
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

  /************************************* refreshScheduleResults **********************************/
  public void refreshScheduleResults()
  {
    // refresh schedule displays and record the revision now shown
    m_shownScheduleRevision = m_plan.getScheduleRevision();
    m_taskData.signalTableChanged();
    m_gui.refreshPlanDetails();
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
