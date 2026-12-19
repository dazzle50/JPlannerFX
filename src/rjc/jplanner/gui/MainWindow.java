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

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javafx.beans.binding.Bindings;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.MenuBar;
import javafx.scene.control.TextField;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import rjc.jplanner.Main;
import rjc.jplanner.gui.reports.AllocationReportWindow;
import rjc.jplanner.gui.reports.ResourceAvailabilityWindow;
import rjc.jplanner.gui.reports.ScheduleExceptionsWindow;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.table.signal.ObservableStatus;
import rjc.table.signal.ObservableStatus.Level;
import rjc.table.view.editor.AbstractCellEditor;

/*************************************************************************************************/
/************************** Main JPlannerFX application window contents **************************/
/*************************************************************************************************/

public class MainWindow extends Scene
{
  private GridPane                   m_grid;                                                    // root grid layout container
  private PlanContext                m_context;                                                 // plan context shared across main window components
  private MenuBar                    m_menus;                                                   // menus at top of scene
  private MainTabs                   m_tabs;                                                    // tabs containing application functionality
  private HBox                       m_statusBar;                                               // status bar at bottom of scene
  private TextField                  m_jobField;                                                // job status field in status bar
  private final Hyperlink            m_exceptionsLink = new Hyperlink( "Schedule Exceptions" ); // details for a partial schedule

  private final Map<Stage, Runnable> m_reports        = new LinkedHashMap<>();                  // open reports and their refresh actions
  private boolean                    m_confirmingUnsavedChanges;                                // whether an unsaved-changes confirmation is active

  /**************************************** constructor ******************************************/
  public MainWindow()
  {
    // main window scene based on grid layout
    super( new GridPane() );
    m_grid = (GridPane) getRoot();

    // create the plan context, menus, and status bar
    m_context = new PlanContext( this );
    m_menus = new MainMenus( m_context );
    m_statusBar = createStatusBar( m_context.getStatus() );
    windowProperty().addListener( ( _, _, _ ) -> refreshTitle() );
    m_context.getUndoStack().addListener( ( _, _ ) -> refreshTitle() );

    // arrange the grid
    m_grid.add( m_menus, 0, 0 );
    m_grid.add( m_statusBar, 0, 2 );
    rebuildTabs();
  }

  /**************************************** loadDefaultPlan ***************************************/
  public void loadDefaultPlan()
  {
    // look for a default file after the main window can own a recovery dialog
    PlanFileActions.loadDefault( m_context, Path.of( "" ) );

    // keep a startup recovery warning visible alongside the newly opened plan
    if ( m_context.recoveryReportProperty().get() == null )
    {
      m_context.getStatus().update( Level.INFO, "JPlannerFX has started" );
      m_context.getStatus().clearAfterMillisecs( 2500 );
    }
  }

  /************************************* createStatusBar *****************************************/
  private HBox createStatusBar( ObservableStatus status )
  {
    // create selectable status fields and a shortcut to the partial schedule details
    TextField statusField = new TextField();
    m_jobField = new TextField();
    for ( TextField field : new TextField[] { statusField, m_jobField } )
    {
      field.setFocusTraversable( false );
      field.setEditable( false );
      field.setBackground( new Background( new BackgroundFill( Color.gray( 0.96 ), null, null ) ) );
      field.setMinWidth( 0.0 );
      field.setMaxWidth( Double.MAX_VALUE );
    }

    // size the job field to its text, including insets and room for the caret
    Text text = new Text();
    text.textProperty().bind( m_jobField.textProperty() );
    text.fontProperty().bind( m_jobField.fontProperty() );
    m_jobField.prefWidthProperty()
        .bind(
            Bindings.createDoubleBinding(
                () -> Math.ceil( text.getLayoutBounds().getWidth() ) + m_jobField.getInsets().getLeft()
                    + m_jobField.getInsets().getRight() + 2.0,
                text.layoutBoundsProperty(), m_jobField.insetsProperty() ) );
    m_jobField.setMinWidth( Region.USE_PREF_SIZE );
    m_jobField.setMaxWidth( Region.USE_PREF_SIZE );
    HBox.setHgrow( statusField, Priority.ALWAYS );

    // display status changes on status-bar using runLater so can handle signals from other threads
    status.addLaterListener( ( sender, msg ) ->
    {
      statusField.setText( status.getMessage() );
      statusField.setStyle( status.getStyle() );
    } );

    m_exceptionsLink.setVisible( false );
    m_exceptionsLink.managedProperty().bind( m_exceptionsLink.visibleProperty() );
    m_exceptionsLink.setOnAction( _ -> showScheduleExceptions() );
    return new HBox( statusField, m_exceptionsLink, m_jobField );
  }

  /*************************************** getJobTextField ***************************************/
  public TextField getJobTextField()
  {
    // return the job status text field in the status bar
    return m_jobField;
  }

  /***************************************** rebuildTabs *****************************************/
  public void rebuildTabs()
  {
    // do nothing if plan not yet available
    if ( m_context == null )
      return;

    // recreate the main window tabs using stored context
    if ( m_tabs != null )
      m_grid.getChildren().remove( m_tabs );

    m_tabs = new MainTabs( m_context );
    m_grid.add( m_tabs, 0, 1 );
    GridPane.setHgrow( m_tabs, Priority.ALWAYS );
    GridPane.setVgrow( m_tabs, Priority.ALWAYS );
    refreshTitle();
  }

  /**************************************** finishEditing ****************************************/
  public void finishEditing()
  {
    // commit focused plan controls before table editing can change the focus
    if ( m_tabs != null )
      m_tabs.finishEditing();
    AbstractCellEditor.endEditing();
  }

  /*************************************** showCalendarSetup *************************************/
  public void showCalendarSetup()
  {
    // use Days first when the calendar editor has no day type to put in a new cycle
    m_tabs.showCalendarSetup( m_context.getPlan().getDayTypes().size() == 0 );
  }

  /************************************* refreshPlanDetails **************************************/
  public void refreshPlanDetails()
  {
    // reload plan fields after a change to inputs or file properties
    if ( m_tabs != null )
      m_tabs.refreshPlanDetails();
    refreshScheduleViews();
  }

  /************************************ refreshScheduleDetails ***********************************/
  void refreshScheduleDetails()
  {
    // publish calculated fields without affecting an active edit
    if ( m_tabs != null )
      m_tabs.refreshScheduleDetails();
    refreshScheduleViews();
  }

  /************************************* refreshScheduleViews ************************************/
  private void refreshScheduleViews()
  {
    // refresh the title and reports even when the Plan tab is hidden
    refreshTitle();
    m_reports.values().forEach( Runnable::run );
  }

  /************************************** refreshReportInputs *************************************/
  void refreshReportInputs()
  {
    // reflect current report fields and date formats after edits or undo, even when already stale
    m_reports.forEach( ( report, refresh ) ->
    {
      if ( report instanceof ResourceAvailabilityWindow availability )
        availability.refreshDisplay();
      else
        refresh.run();
    } );
  }

  /************************************* showAllocationReport ************************************/
  public void showAllocationReport()
  {
    // open a fresh report for the current plan with its own view and filter
    var report = new AllocationReportWindow( m_context.getPlan() );
    showReport( report, report::refresh );
  }

  /*********************************** showScheduleExceptions ************************************/
  public void showScheduleExceptions()
  {
    // open a fresh schedule exceptions report for the current plan
    var report = new ScheduleExceptionsWindow( m_context.getPlan() );
    showReport( report, report::refresh );
  }

  /******************************* refreshSchedulePreflightFailure *******************************/
  public void refreshSchedulePreflightFailure()
  {
    // offer the report and update open banners without rebuilding the retained rows
    refreshScheduleExceptionsLink();
    for ( Stage report : m_reports.keySet() )
      if ( report instanceof ScheduleExceptionsWindow exceptions )
        exceptions.refreshPreflightFailure();
  }

  /*********************************** showResourceAvailability ***********************************/
  public void showResourceAvailability()
  {
    // open a fresh resource availability report for the current plan
    var report = new ResourceAvailabilityWindow( m_context.getPlan() );
    showReport( report, report::refresh );
  }

  /****************************************** showReport *****************************************/
  private void showReport( Stage report, Runnable refresh )
  {
    // track the report while open and detach its contents once it closes
    report.addEventHandler( WindowEvent.WINDOW_HIDDEN, event ->
    {
      m_reports.remove( report );
      report.getScene().setRoot( new Group() );
    } );

    m_reports.put( report, refresh );
    report.show();
  }

  /***************************************** refreshTitle *****************************************/
  private void refreshTitle()
  {
    // show the plan name, saved state, and schedule status in the window title
    if ( !( getWindow() instanceof Stage stage ) )
      return;

    // translate schedule state into text
    var plan = m_context.getPlan();
    refreshScheduleExceptionsLink();
    String status = plan.isScheduleOutOfDate() ? "Schedule out of date" : switch ( plan.getScheduleOutcome() )
    {
      case NONE -> "Not scheduled";
      case COMPLETE -> "Schedule complete";
      case PARTIAL -> "Schedule incomplete";
    };

    // update the window title
    String title = "(" + status + " ) – JPlannerFX  " + Main.VERSION;
    if ( plan.getFilename() != null && !plan.getFilename().isEmpty() )
      title = plan.getFilename() + ( m_context.isClean() ? "" : "*" ) + " " + title;
    stage.setTitle( title );
  }

  /********************************* refreshScheduleExceptionsLink ******************************/
  private void refreshScheduleExceptionsLink()
  {
    // offer details for a rejected request even when an earlier schedule is complete
    var plan = m_context.getPlan();
    m_exceptionsLink.setVisible(
        plan.getSchedulePreflightFailure() != null || plan.getScheduleOutcome() == ScheduleOutcome.PARTIAL );
  }

  /**************************************** confirmExit ******************************************/
  public boolean confirmExit()
  {
    // use the shared prompt for exit, including plans awaiting a recovered copy
    return confirmUnsavedChanges( "Exit JPlannerFX", "Do you want to save before exiting?" );
  }

  /************************************ confirmUnsavedChanges ************************************/
  public boolean confirmUnsavedChanges( String title, String header )
  {
    // confirm whether the caller can proceed after checking for edits and recovered data

    // modal dialogs run a nested event loop; ignore New and Exit requests until this confirmation finishes
    if ( m_confirmingUnsavedChanges )
      return false;

    m_confirmingUnsavedChanges = true;
    try
    {
      // commit active edits before checking cleanliness, including keyboard-triggered actions
      finishEditing();
      if ( m_context.isClean() )
        return true;

      // keep asking after an unsuccessful save; fresh dialogs do not retain the previous result
      while ( true )
      {
        boolean hasFilename = !m_context.getPlan().getFilename().isBlank();
        var save = new ButtonType( "Save", ButtonData.YES );
        var saveAs = new ButtonType( "Save As", hasFilename ? ButtonData.OTHER : ButtonData.YES );
        var discard = new ButtonType( "Discard", ButtonData.NO );
        var alert = new Alert( AlertType.CONFIRMATION, null, save, saveAs, discard, ButtonType.CANCEL );
        if ( !hasFilename )
          alert.getButtonTypes().remove( save );
        alert.initOwner( getWindow() );
        alert.setTitle( title );
        alert.setHeaderText( header );

        // keep the declared button order without gaps between button groups
        var buttonBar = (ButtonBar) alert.getDialogPane().lookup( ".button-bar" );
        buttonBar.setButtonOrder( ButtonBar.BUTTON_ORDER_NONE );

        ButtonType choice = alert.showAndWait().orElse( ButtonType.CANCEL );
        if ( choice == save )
        {
          if ( PlanFileActions.saveCurrent( m_context ) )
            return true;
        }
        else if ( choice == saveAs )
        {
          if ( PlanFileActions.saveAs( m_context ) )
            return true;
        }
        else
          return choice == discard;
      }
    }
    finally
    {
      m_confirmingUnsavedChanges = false;
    }
  }

  /************************************** closePlanWindows ***************************************/
  public void closePlanWindows()
  {
    // close a snapshot because hiding each report removes it from the open list
    List.copyOf( m_reports.keySet() ).forEach( Stage::close );

    // closing stages changes JavaFX's window list, so inspect a snapshot
    for ( Window window : List.copyOf( Window.getWindows() ) )
      if ( window instanceof Stage stage && stage.getScene() != null && stage.getScene().getRoot() instanceof MainTabs )
        stage.close();
  }

}
