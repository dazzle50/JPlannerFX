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

package rjc.jplanner.storage;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.Map;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.resources.Resources;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskHierarchy;
import rjc.jplanner.plan.tasks.Tasks;

/*************************************************************************************************/
/******************************* Writing plan data to XML files **********************************/
/*************************************************************************************************/

public final class XmlPlanWriter
{
  private Plan m_plan;

  /******************************************** write ********************************************/
  public void write( Plan plan, XmlWriter xml ) throws Exception
  {
    // write plan inputs and any retained schedule to XML

    // reject malformed outlines before emitting plan data rather than saving an unloadable hierarchy
    var tasks = plan.getTasks();
    if ( tasks.size() > Tasks.MAX_SAVED_ROWS )
      throw new IOException( "Task table exceeds the supported saved row limit" );
    var hierarchy = tasks.buildHierarchy();

    // resolve task IDs once for predecessor links and retained allocations
    var taskRows = new IdentityHashMap<Task, Integer>();
    for ( int row = 0; row < tasks.size(); row++ )
    {
      var task = tasks.get( row );
      if ( !task.isBlank() )
        taskRows.putIfAbsent( task, row );
    }

    // write plan to XML stream
    m_plan = plan;
    xml.startElement( XmlLabels.XML_PLAN_DATA );
    xml.attribute( XmlLabels.XML_TITLE, m_plan.getTitle() );
    xml.attribute( XmlLabels.XML_START, m_plan.getDefaultStart() );
    xml.attribute( XmlLabels.XML_CALENDAR, m_plan.getDefaultCalendar() );
    if ( m_plan.getDefaultCalendar() == null && !m_plan.getCalendars().isEmpty() )
      xml.attribute( XmlLabels.XML_CALENDAR_UNSET, true ); // legacy blank names fall back to the first calendar
    xml.attribute( XmlLabels.XML_ROUNDING, m_plan.getDefaultEndRounding() );
    xml.attribute( XmlLabels.XML_DT_FORMAT, m_plan.getDateTimeFormat() );
    xml.attribute( XmlLabels.XML_D_FORMAT, m_plan.getDateFormat() );
    xml.attribute( XmlLabels.XML_NOTES, m_plan.getNotes() );

    // write day, calendar, resource, and task data
    writeDayTypes( xml );
    writeCalendars( xml );
    writeResources( xml );
    writeTasks( xml, hierarchy, taskRows );
    XmlScheduleResults.write( m_plan, xml, hierarchy, taskRows );

    xml.endElement(); // XML_PLAN_DATA
  }

  /**************************************** writeDayTypes ****************************************/
  private void writeDayTypes( XmlWriter xml ) throws Exception
  {
    // write day-type definitions
    var days = m_plan.getDayTypes();
    xml.startElement( XmlLabels.XML_DAY_DATA );

    int id = 0;
    for ( var day : days )
    {
      xml.startElement( XmlLabels.XML_DAY );

      xml.attribute( XmlLabels.XML_ID, id++ );
      xml.attribute( XmlLabels.XML_NAME, day.getName() );
      xml.attribute( XmlLabels.XML_WORK, XmlHundredths.format( day.getEquivalentDayHundredths() ) );

      // write work periods
      int pid = 0;
      for ( var period : day.getWorkPeriods() )
      {
        xml.startElement( XmlLabels.XML_PERIOD );
        xml.attribute( XmlLabels.XML_ID, pid++ );
        xml.attribute( XmlLabels.XML_START, period.getStart() );
        xml.attribute( XmlLabels.XML_END, period.getEnd() );
        xml.endElement(); // end XML_PERIOD
      }

      xml.endElement(); // end XML_DAY
    }

    xml.endElement(); // end XML_DAY_DATA
  }

  /*************************************** writeCalendars ****************************************/
  private void writeCalendars( XmlWriter xml ) throws Exception
  {
    // write calendar definitions
    var calendars = m_plan.getCalendars();
    xml.startElement( XmlLabels.XML_CAL_DATA );

    int id = 0;
    for ( var calendar : calendars )
    {
      xml.startElement( XmlLabels.XML_CALENDAR );

      xml.attribute( XmlLabels.XML_ID, id++ );
      xml.attribute( XmlLabels.XML_NAME, calendar.getName() );
      xml.attribute( XmlLabels.XML_ANCHOR, calendar.getAnchor() );

      // write normal cycle days
      int normalId = 0;
      for ( var normalDay : calendar.getNormals() )
      {
        xml.startElement( XmlLabels.XML_NORMAL );
        xml.attribute( XmlLabels.XML_ID, normalId++ );
        xml.attribute( XmlLabels.XML_DAY, m_plan.getIndex( normalDay ) ); // reference to day ID
        xml.endElement(); // end XML_NORMAL
      }

      // write exceptions
      for ( var exceptionEntry : calendar.getExceptions().entrySet() )
      {
        xml.startElement( XmlLabels.XML_EXCEPTION );
        xml.attribute( XmlLabels.XML_DATE, exceptionEntry.getKey() );
        xml.attribute( XmlLabels.XML_DAY, m_plan.getIndex( exceptionEntry.getValue() ) ); // reference to day ID
        xml.endElement(); // end XML_EXCEPTION
      }

      xml.endElement(); // end XML_CALENDAR
    }

    xml.endElement(); // end XML_CAL_DATA
  }

  /*************************************** writeResources ****************************************/
  private void writeResources( XmlWriter xml ) throws Exception
  {
    // write resource definitions
    var resources = m_plan.getResources();
    if ( resources.size() > Resources.MAX_SAVED_ROWS )
      throw new IOException( "Resource table exceeds the supported saved row limit" );
    xml.startElement( XmlLabels.XML_RES_DATA );
    xml.attribute( XmlLabels.XML_COUNT, resources.size() );

    int id = -1;
    for ( var resource : resources )
    {
      id++;

      // skip blank resources
      if ( resource.isBlank() )
        continue;

      xml.startElement( XmlLabels.XML_RESOURCE );

      xml.attribute( XmlLabels.XML_ID, id );
      xml.attribute( XmlLabels.XML_INITIALS, resource.getInitials() );

      var name = resource.getValue( Resource.FIELD.Name.ordinal() );
      if ( name != null )
        xml.attribute( XmlLabels.XML_NAME, name );

      var org = resource.getValue( Resource.FIELD.Organisation.ordinal() );
      if ( org != null )
        xml.attribute( XmlLabels.XML_ORG, org );

      var group = resource.getValue( Resource.FIELD.Group.ordinal() );
      if ( group != null )
        xml.attribute( XmlLabels.XML_GROUP, group );

      var role = resource.getValue( Resource.FIELD.Role.ordinal() );
      if ( role != null )
        xml.attribute( XmlLabels.XML_ROLE, role );

      var alias = resource.getValue( Resource.FIELD.Alias.ordinal() );
      if ( alias != null )
        xml.attribute( XmlLabels.XML_ALIAS, alias );

      var start = resource.getValue( Resource.FIELD.Start.ordinal() );
      if ( start != null )
        xml.attribute( XmlLabels.XML_START, start );

      var end = resource.getValue( Resource.FIELD.End.ordinal() );
      if ( end != null )
        xml.attribute( XmlLabels.XML_END, end );

      xml.attribute( XmlLabels.XML_AVAIL, XmlHundredths.format( resource.getAvailableHundredths() ) );

      var comment = resource.getValue( Resource.FIELD.Comment.ordinal() );
      if ( comment != null )
        xml.attribute( XmlLabels.XML_COMMENT, comment );

      // write calendar reference
      var calendar = resource.getCalendar();
      if ( calendar != null )
        xml.attribute( XmlLabels.XML_CALENDAR, m_plan.getIndex( calendar ) );

      xml.endElement(); // end XML_RESOURCE
    }

    xml.endElement(); // end XML_RES_DATA
  }

  /**************************************** writeTasks ******************************************/
  private void writeTasks( XmlWriter xml, TaskHierarchy hierarchy, Map<Task, Integer> taskRows ) throws Exception
  {
    // write task definitions
    var tasks = m_plan.getTasks();
    xml.startElement( XmlLabels.XML_TASK_DATA );
    xml.attribute( XmlLabels.XML_COUNT, tasks.size() );
    boolean retained = m_plan.getScheduleOutcome() != Plan.ScheduleOutcome.NONE;

    int id = -1;
    for ( var task : tasks )
    {
      id++;

      // skip blank tasks
      if ( id != 0 && task.isBlank() )
        continue;

      xml.startElement( XmlLabels.XML_TASK );

      xml.attribute( XmlLabels.XML_ID, id );
      if ( !task.isBlank() )
        xml.attribute( XmlLabels.XML_TITLE, task.getValue( Task.FIELD.Title.ordinal() ) );
      xml.attribute( XmlLabels.XML_INDENT, task.getIndent() );
      xml.attribute( XmlLabels.XML_TYPE, task.getTaskType().name() );
      xml.attribute( XmlLabels.XML_DURATION, task.getValue( Task.FIELD.Duration.ordinal() ) );
      xml.attribute( XmlLabels.XML_PRIORITY, task.getValue( Task.FIELD.Priority.ordinal() ) );

      // write optional work effort
      var work = task.getValue( Task.FIELD.Work.ordinal() );
      if ( work != null )
        xml.attribute( XmlLabels.XML_WORK, work );

      // retained schedules store derived dates in the result section; keep fixed inputs in task data
      boolean leaf = id != 0 && !hierarchy.hasChildren( id );
      var start = task.getValue( Task.FIELD.Start.ordinal() );
      var type = task.getTaskType();
      if ( start != null && ( !retained || leaf && type.hasFixedStart() ) )
        xml.attribute( XmlLabels.XML_START, start );

      var end = task.getValue( Task.FIELD.End.ordinal() );
      if ( end != null && ( !retained || leaf && type.hasFixedEnd() ) )
        xml.attribute( XmlLabels.XML_END, end );

      var deadline = task.getValue( Task.FIELD.Deadline.ordinal() );
      if ( deadline != null )
        xml.attribute( XmlLabels.XML_DEADLINE, deadline );

      // write optional string fields
      var predecessors = task.getPredecessors();
      if ( predecessors != null )
        xml.attribute( XmlLabels.XML_PREDS, predecessors.toSavedText( taskRows ) );

      var resources = task.getValue( Task.FIELD.Resources.ordinal() );
      if ( resources != null )
        xml.attribute( XmlLabels.XML_RESOURCES, resources.toString() );

      var rounding = task.getValue( Task.FIELD.Rounding.ordinal() );
      if ( rounding != null )
        xml.attribute( XmlLabels.XML_ROUNDING, rounding );

      var comment = task.getValue( Task.FIELD.Comment.ordinal() );
      if ( comment != null )
        xml.attribute( XmlLabels.XML_COMMENT, comment );

      xml.endElement(); // end XML_TASK
    }

    xml.endElement(); // end XML_TASK_DATA
  }

}
